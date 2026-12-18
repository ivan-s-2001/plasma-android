# REV-FIX-SS-3 — финальное ревью правок синхронизации и истории

Дата: 2026-12-06. Объект: ветка `contributor/fix-sync-state-startup`, дельта `4200031..2a76ede` (7 коммитов `792e894…2a76ede` поверх ревью REV-FIX-SS-2). Авторы — Codex `gpt-6.2-astra`/`sol`; ревьюер — Claude `claude-sonnet-5-5`. Продуктовый код не менялся. Добавлена одна проверочная фаза `sharedWrite` в `SyncReviewProbe` (доказывает F1). Задания автора `docs/agents/tasks/FIX-SS-*.md` в ветке нет; приёмка сверена с [REV-FIX-SS-2](REV-FIX-SS-2.md), [REV-sync-state](REV-sync-state.md), отчётом `docs/agents/reports/FIX-SS-2.md` и пунктами (а)–(д) задания ревью. ТВ `.94` не трогался, `./gradlew --stop` не выполнялся.

## Вердикт

**Мержить после правок (одна находка P2 и три P3; блокирующих P0/P1 нет).** Оба P1 из REV-FIX-SS-2 закрыты и воспроизведены как закрытые: карантин при `SQLiteBlobTooBigException` больше не откатывается (запись позиции 4242 мс сохраняется), избранное и общая настройка переживают карантин, порог публикации 3 мин и немедленная выдача на паузе/остановке работают, wire v1 и схема v9 не тронуты, 33 + 502 юнит-теста зелёные. Остаётся одна содержательная дыра: БД, повреждённая **до** появления резервной копии, после запуска не падает, но остаётся в состоянии «читать нельзя, писать нельзя, выхода нет» (F1). Запись в `docs/11-decisions.md` приписывает владельцу решения, источник которых в репозитории не найден (вопрос Q1).

## Критерии приёмки

| Пункт | Статус | Где / чем проверено |
| --- | --- | --- |
| REV-FIX-SS-2 P1-1: карантин при `SQLiteException` не откатывается, позиция не теряется | **выполнено** | `HistoryDatabase.kt` `readableStateChunks()` (`@Transaction` с `try/catch` внутри), `SharedSyncStore.kt:164–182`. `bigrow → холодный старт → chunks → tail`: `[-1:3000000] [0:417] quarantined=true`, `position after flush write = 4242`; `Quarantining` в logcat 1 раз (было 30); `atomicTail` — «quarantine and final position committed in one write» |
| REV-FIX-SS-2 P1-2: карантин не теряет избранное и общие настройки | **выполнено** (для БД с резервной копией) | `persistState` + `readRecoveryCopy`, `SharedSyncStore.kt:233–262`. `lossSeed → старт → lossVerify`: «favorites and settings survived»; мутант без восстановления записей падает (M-G2) |
| REV-FIX-SS-2 P2-1: тесты ловят защиты | **выполнено, с оговоркой** | 33 JVM-теста ядра + `SyncRuntimeFailureTest`; мутации ниже: 8 из 10 пойманы; выжили две охранные `catch` (F2) |
| REV-FIX-SS-2 P2-2: обработчик `appScope` не глотает чужие исключения | **выполнено** | `AppContainer.kt:76–79`, `SyncRuntime.kt:22–34`; `SyncRuntimeFailureTest.syncHandlerRecognizesStorageAndDelegatesUnexpectedFailures` (SyncFailure → `setupError`, `IllegalStateException` и `OutOfMemoryError` → родительский обработчик). Обработчик `AppContainer` отдельно не мутировался |
| REV-FIX-SS-2 P2-3: временные `SQLiteException` не карантин и не вечная пауза | **выполнено** | `isStateReadFailure` сужен до `SQLiteBlobTooBigException` и `SerializationException`; `asSyncFailure()` → `TEMPORARY_FAILURE`, он в `RETRYABLE`. `dbErrors` на tv34 — ок; мутации M-C и M-D пойманы |
| REV-FIX-SS-2 P2-4: решение записано | **частично** | запись есть (`docs/11-decisions.md:10`), но источник решения владельца не подтверждён (Q1); дорожная карта не менялась (по правилам AGENTS.md статусы — только там) |
| REV-FIX-SS-2 P3-2: выход из внешнего плеера сбрасывает позицию | **выполнено** | `ExternalPlayerHistory.kt:37` `flush = true` |
| (а) `Protocol.kt` совместим с wire v1 и записанным в облаке | **выполнено** | см. ниже |
| (б) падение при старте со старой БД без резервной копии | **закрыто как падение, не закрыто как состояние** | F1 |
| (в) порог 3 мин и немедленная выдача | **выполнено** | см. ниже |
| (г) запись в `11-decisions.md` точна и не выдумана | **частично** | Q1 и F1 |
| (д) схема v9 без изменений | **выполнено** | см. ниже |

## Ответы на пункты (а)–(д)

**(а) `Protocol.kt` и wire v1.** `git diff 3819b2b..2a76ede -- Protocol.kt` целиком (20 вставок / 8 удалений): `SyncState` получил интерфейс `SyncReadView`, `override` у четырёх полей и поле `progressPendingSince: MutableMap<String, Long> = mutableMapOf()`; `SyncError` получил значение `TEMPORARY_FAILURE`; `SyncFailure` стал `open`. Классы wire — `Event`, `Packet`, `Snapshot`, `Receipt`, блоки — не тронуты; `providers/`, `SnapshotTransfer.kt`, `SyncDestination.kt` не менялись с `3819b2b` (пустой `git diff --stat`). `SyncState` не входит ни в один wire-тип (локальный JSON состояния в `sync_state_chunks` и файл `FileSyncStore`). Новое поле имеет значение по умолчанию, поэтому уже сохранённое локальное состояние без него читается; в `Packet`/`Snapshot` оно не попадает. `SyncCoreProbe` («oversized v7 state migration PASS») и `SyncRuntimeProbe` («plain Drive data, explicit choice, cloud exchange and restart PASS») проходят на tv34. Реальные пакеты Drive не проверялись. Единственная несовместимость — в обратную сторону: см. F3.

**(б) «Падение при старте со старой повреждённой БД без резервной копии».**
- *Что именно падало.* Коммит `aabe1c4` ввёл `MissingRecoveryCopy : SyncFailure(STORAGE)`: `readState` бросает его, если состояние нечитаемо, а `sync.recovery.v1.count` в `local_meta` отсутствует (БД, созданная до этой версии и повреждённая до первой записи состояния). Исключение шло вверх по холодным потокам `SettingsRepository.sharedSettings` и `FavoritesRepository.entries`, по `ProfileRepository.initialize()` и `SettingsRepository.language()` и завершало Activity. Воспроизведено мутациями: снятие `catch` в `SettingsRepository` (M-I) и в `FavoritesRepository` (M-K) даёт `FATAL EXCEPTION: main … MissingRecoveryCopy: STORAGE` при холодном старте на `legacyLoss`. Это регрессия внутри ветки (введена в `aabe1c4`, обработана только в `2a76ede`), а не дефект уже выпущенного кода.
- *Что исправлено.* Те же места ловят `MissingRecoveryCopy` и работают на локальных настройках и истории; `HistoryDao.record()` при этом исключении пишет черновик позиции (`HistoryDatabase.kt:289–294`). Проверено: `legacyLoss` (до и после онбординга) → холодный старт → процесс жив, `tail` пишет 4242 мс, `verifyLegacy` — «original legacy state preserved» (блок `undecodable` на месте, карантина нет).
- *Данные не теряются, но остаются недоступны навсегда.* См. F1.

**(в) Порог 3 мин и немедленная выдача.** Код: `SyncCore.kt:97–110` (начало окна наследуется между тиками, после выдачи окно считается от метки выданной позиции), `SyncCore.kt:114–120` (`dueBefore = clock() − 3 мин`, граница включительная), `SharedSyncStore.kt:79–83` (при `flush` удержание снимается и растёт значимая ревизия), `PlaybackController.kt:652` (`save(…, flush = true)` по умолчанию, тики передают `false`). Свидетельства на tv34: `growth 240 тиков × 2 маршрута` → `sync_events=20 sync_receipts=0` (по одному событию на 12 тиков = 3 мин); `killsim` — за 44 999 мс до срока 0 событий, в срок 1 на 195 000 мс, черновиков 0; `HistoryProbe play` на реальном видео — позиция в пакете сразу после паузы (62 133 мс), после ухода в фон `PlaybackController.stop()` (62 973 мс) и после повторного старта (62 996 мс); `resume` и `journal` проходят. Юнит `SyncCoreTest.continuousProgressOffersLatestPositionEveryThreeMinutes` проверяет события на тиках 12 и 24 из 25. Побочный эффект: после долгой паузы первая позиция нового сеанса выдаётся в ближайшем обмене (окно считается от метки прежней выданной позиции) — один лишний шаг публикации на возобновление, безвредно. Конец просмотра и внешний плеер идут через `flush = ended`/`flush = true`; отдельно я конец на эмуляторе не проверял.

**(г) Запись в `docs/11-decisions.md`.** Формат, якоря и ссылки целы; шапка обновлена (`2026-12-06`). Содержание: «владелец» утвердил (1) блоки состояния и индексируемый журнал, (2) порог «не реже раза в три минуты» с немедленной выдачей на паузе/остановке/фоне/конце, (3) карантин с восстановлением истории и общих регистров. Источник нашёлся только для постановки вопроса: REV-sync-state Q1 спрашивал про **5 минут**. Подтверждения владельца с числом «3», а также решений (1) и (3) в репозитории нет (Q1). `docs/24-sync-runtime.md` содержит верную формулировку «если состояние было повреждено до создания резервной копии, … сообщает об ошибке хранилища», но умалчивает, что общие записи (избранное, настройки, создание профиля) после этого недоступны без пути восстановления (F1).

**(д) Схема v9.** `git diff 6120946 -- app-tv/schemas` пуст; `identityHash` `9.json` — `345f563481a15254484784c66650de32`. Новые данные лежат в существующей `local_meta` (`sync.recovery.v1.*`); `Room.Callback.onCreate` вставляет `sync.recovery.v1.count = 0` для свежей БД. Миграций нет.

## Находки

### F1. P2 | ПОДТВЕРЖДЕНО | `SharedSyncStore.kt:167`, `HistoryDatabase.kt:289–294`, `docs/24-sync-runtime.md` | БД с повреждённым состоянием и без резервной копии → «читать и писать общие данные нельзя, выхода нет»

Сценарий: существующая БД (создана до этой версии, `sync.recovery.v1.count` нет) с нечитаемым состоянием — это ровно та группа пользователей, у которых исходный краш (`SQLiteBlobTooBigException`) и произошёл. Запуск: без падения, но любая транзакция `HistorySyncStore` бросает `MissingRecoveryCopy` (проба `sharedWrite`: «shared write after legacy damage: MissingRecoveryCopy»; контрольная БД без повреждения доходит дальше чтения состояния и получает `IllegalArgumentException` проверки схемы). Следствия:
- избранное и общие настройки — пустые/по умолчанию и не записываются (по коду `FavoritesRepository.toggle` → `bookmarkError`, `SettingsRepository.setAll` → исключение);
- создание профиля не проходит: на tv34 (`legacyLoss -e onboarded false`) онбординг останавливается на шаге 3, кнопка «Далее» возвращает «Не удалось сохранить данные. Повторите попытку.», повтор не помогает; шаг 2 показывает «Не удалось сохранить настройки синхронизации.» (скриншоты: `/tmp/claude-1000/ss3/o4.png`, `o10.png`; в репозиторий не добавлены);
- синхронизация не стартует (`setupError = STORAGE`); исходные блоки остаются навсегда, в коде нет пути, который их прочитает, починит или очистит (в приложении нет «сбросить состояние синхронизации»; `pm clear` стёр бы историю и профили).

Защита автора (steelman): сознательно не терять избранное и общие настройки (P1-2 из REV-FIX-SS-2) и не падать; позиция продолжает сохраняться локально (`tail` = 4242). Это верно, и «не падать» работает. Но докуда ведёт эта защита: данные не теряются байтово, но пользователь не может ни увидеть, ни изменить их, ни вернуть, а документ обещает «до восстановления», которого в коде нет.
Что исправить (критерий): для такой БД должен существовать выход — либо автоматическая попытка частичного восстановления из блоков (как делала `migrateOnce`/`importHistory` до `aabe1c4`) с последующим карантином, либо явное действие пользователя («Сбросить хранилище синхронизации») с сообщением; во всех случаях создание профиля и запись настроек должны снова работать. Минимум — внести это ограничение в `docs/24-sync-runtime.md` и показать пользователю причину, а не «Повторите попытку».

### F2. P3 | ПОДТВЕРЖДЕНО | `ProfileRepository.kt:193`, `SettingsRepository.kt:486`, `SharedSyncStore.kt:164–182` | Охранные `catch (MissingRecoveryCopy)` в двух местах и сама ветка «нет резервной копии» не покрыты проверкой

Мутации M-J (`ProfileRepository.initialize`: `catch (MissingRecoveryCopy)` → другой тип) и M-L (`SettingsRepository.language`: то же) **выжили**: `legacyLoss → холодный старт` оставляет процесс живым, а JVM-тестов на `MissingRecoveryCopy` нет вообще (`grep MissingRecoveryCopy app-tv/src/test` пуст); всё держится на фазах `SyncReviewProbe`, которые не входят в `./gradlew test`. Остальные охранные точки (M-E, M-I, M-K) пойманы. Что исправить: тест/фаза, где `ProfileRepository.initialize()` и `SettingsRepository.language()` вызываются на БД без резервной копии и проверяется результат (локальный выбор профиля доступен, язык `ru-RU`).

### F3. P3 | ВЕРОЯТНО | `Protocol.kt:8` (`ignoreUnknownKeys = false`), `Protocol.kt:76` | Откат на предыдущую сборку после запуска этой не читает состояние

Состояние пишется с `encodeDefaults = true`, значит в JSON появляется `progressPendingSince` (и `TEMPORARY_FAILURE` в сохранённом `ProviderStatus`). Старая сборка с `ignoreUnknownKeys = false` получит `SerializationException`; в ней этот случай — исходная ветка карантина/краша. Не воспроизводилось (старый APK не собирался). Актуально только для отката/сайдлоада; wire и облако не затронуты. Что исправить: ничего, если откат не поддерживается; иначе записать в [docs/22](../../22-sync-contract.md) как односторонний переход.

### F4. P3 | ПОДТВЕРЖДЕНО | `docs/agents/reports/FIX-SS-2.md` | Заявление «JVM и tv34 вместе ловят 12 из 12 мутаций» я воспроизвёл не целиком

Подтверждены аналоги M1 (порог), M5 (потеря записей карантина), M7 (классификация обмена) и новые; M2–M4, M6, M8–M12 автора я не повторял (раздел «Мутации»). Само по себе заявление не опровергнуто; новых расхождений в числах не найдено (см. «Честность отчёта автора»).

## Прогоны

Все 2026-12-06, JDK 21, Gradle 9.9.1 (`--offline`), ветка `contributor/rev-fix-ss-3` с `HEAD = 2a76ede` + моя фаза пробы.

| Команда | Код | Время | Результат |
| --- | ---: | ---: | --- |
| `./gradlew :core:sync:test :app-tv:testDebugUnitTest` | 0 | 10,9 с | XML: `:core:sync` 33, `:app-tv` 502, 0 падений/ошибок/пропусков (задача `:app-tv:testDebugUnitTest` была `FROM-CACHE`) |
| `./gradlew :core:sync:test :app-tv:testDebugUnitTest --rerun` | 0 | 6 с | те же 33 и 502 в XML; `--rerun` относится к последней задаче, ядро — из кеша; ядро исполнялось реально в прогонах мутаций |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` | 0 | 7,4 с | BUILD SUCCESSFUL |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0 | 55 с | BUILD SUCCESSFUL, 148 задач |

Эмулятор tv34 (Android TV API 34), порт 5596, `-no-window -read-only -no-snapshot -no-audio`, перед ним `adb devices` пуст; завершён `adb -s emulator-5596 emu kill` (`OK: killing emulator, bye bye`), после — `adb devices` пуст. Пробы (все instrumentation code −1, если не сказано иное):

| Фаза | Результат |
| --- | --- |
| `bigrow → старт → chunks → tail`, `atomicTail` | `[-1:3000000] [0:417] quarantined=true`; 4242 мс; PID стабилен; `Quarantining` — 1 строка |
| `lossSeed → старт → lossVerify` | favorites and settings survived |
| `oversize → verifyRecovery`, `poison → verifyPoison` | пройдены |
| `legacyLoss` (`onboarded=true`/`false`) `→ старт → tail → verifyLegacy` | процесс жив, 4242 мс, исходное состояние сохранено |
| `sharedWrite` после `legacyLoss` (моя фаза) | `MissingRecoveryCopy` — F1 |
| `dbErrors`, `forget`, `killsim` | пройдены (`killsim`: до срока 0, в срок 1, позиция 195 000, черновиков 0) |
| `growth 240×2` | `sync_events=20 sync_receipts=0 drafts=0 db_bytes=200704` |
| `bigsnap 350400` | снимок 1203 мс, `SnapshotBlocks.write` 416 мс, ACK 3250 мс; `bigsnap 800000` → `QUOTA before snapshot allocation` |
| `SyncCoreProbe` (31 с), `SyncRuntimeProbe` (5 с) | PASS |
| `HistoryProbe play`, `resume`, `journal` (flaky-server на `127.0.0.1:18096`, `bridge-video.mkv`) | пауза 62 133, фон 62 973, повторный старт 62 996; resume с 57 996; journal 16 событий |

## Мутации

Каждая применялась отдельно, откатывалась `git checkout -- <файл>`; в коммит не попали.

| # | Мутация | Файл | Результат |
| --- | --- | --- | --- |
| M-A | начало окна не наследуется (`it.changed.timeMs` вместо `progressPendingSince[it.id] ?: …`) | `SyncCore.kt:103` | **поймана**: `SyncCoreTest.continuousProgress…`, `localProgressCoalesces…` (7 с) |
| M-B | порог публикации сдвинут на −2 мин | `SyncCore.kt:119` | **поймана**: те же два теста (4 с) |
| M-C | `exchangeError`: неизвестное исключение → `STORAGE` вместо `TEMPORARY_FAILURE` (вариант M7 автора) | `Providers.kt` | **поймана**: `unexpectedExchangeFailureBacksOffWhileCancellationEscapes` (4 с) |
| M-D | `TEMPORARY_FAILURE` убран из `RETRYABLE` | `SyncScheduler.kt:154` | **поймана**: `storageContentionRetriesWithoutManualResume` (3 с) |
| M-F | `removeProgressHold` не чистит `progressPendingSince` | `Protocol.kt:81` | **поймана**: те же `SyncCoreTest` (8 с) |
| M-E | `record()` не ловит `MissingRecoveryCopy` | `HistoryDatabase.kt:290` | **поймана** эмулятором: `legacyLoss → tail` → `FAILED … MissingRecoveryCopy` |
| M-G2 | карантин не переносит записи резервной копии | `SharedSyncStore.kt:170` | **поймана** эмулятором: `lossVerify` → `LOST after quarantine: favorite=false torrserverUrl=false records=0` |
| M-I | `SettingsRepository.sharedSettings` не ловит `MissingRecoveryCopy` | `SettingsRepository.kt:395` | **поймана**: `FATAL EXCEPTION: main … MissingRecoveryCopy` при старте |
| M-K | `FavoritesRepository.entries` не ловит `MissingRecoveryCopy` | `FavoritesRepository.kt:71` | **поймана**: `FATAL EXCEPTION` при старте |
| M-J | `ProfileRepository.initialize` не ловит `MissingRecoveryCopy` | `ProfileRepository.kt:193` | **ВЫЖИЛА** (старт и `tail` проходят) — F2 |
| M-L | `SettingsRepository.language` не ловит `MissingRecoveryCopy` | `SettingsRepository.kt:486` | **ВЫЖИЛА** — F2 |

Ещё одна «мутация» — `MH` (убрать значение по умолчанию у `progressPendingSince`) — не компилируется; теста на чтение состояния без нового поля нет, но по семантике kotlinx.serialization (поле с умолчанием необязательно) совместимость обеспечена.

## Визуальная проверка

UI в дельте не менялся (кроме строк `TEMPORARY_FAILURE` в `SyncSettings.kt` и `OnboardingSync.kt`, они не открывались). Скриншоты экранов онбординга на tv34 снимались как свидетельство F1 (`/tmp/claude-1000/ss3/`, не в репозитории). Сравнение с дизайн-системой не выполнялось.

## Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| 33 теста ядра + 502 теста приложения, 0 падений | совпадает (XML) |
| `./gradlew … lintDebug` — 0, 148 задач | совпадает (0, 148, 55 с против 53,51 с) |
| Схема v9 `345f5634…`, `git diff 6120946 -- app-tv/schemas` пуст | совпадает |
| `bigrow → chunks → tail`: `[-1:3000000] [0:417] quarantined=true`, 4242 мс | совпадает |
| `growth`: «по одному событию каждые 12 тиков на обоих маршрутах; `sync_events=20 sync_receipts=0`» | совпадает |
| `bigsnap 350400`: снимок 1235 мс, ACK 3290 мс; `800000` → QUOTA | у меня 1203 мс и 3250 мс, QUOTA — совпадает |
| `killsim`: за 1 мс до срока 0 событий, в срок 1, 195 000 | совпадает (у меня граница 44 999/45 000 мс после последнего тика) |
| «При старте со старой повреждённой БД … MissingRecoveryCopy доходил до Compose и завершал Activity» | воспроизведено мутациями M-I, M-K |
| «приложение сохраняет исходные блоки и сообщает об ошибке хранилища» | блоки сохранены; «сообщает» — общее «Не удалось сохранить…», не про хранилище; выхода нет (F1) |
| «JVM и tv34 вместе ловят 12 из 12 мутаций» | частично повторено (F4); охранные `catch` для профиля и языка мутации не ловят (F2) |
| «Владелец утвердил …» | источник не найден (Q1) |
| `testDebugUnitTest` «переиспользован» после теста ядра | автор это честно оговорил; я его перезапускал |

## Вопросы

- **Q1. Решение владельца.** В репозитории нет подтверждения, что владелец утвердил «три минуты» (REV-sync-state Q1 спрашивал про пять), блоки состояния и индексируемый журнал, а также карантин «с восстановлением … общих регистров» как продуктовое решение. Координатору: подтвердить источник или переписать запись в `docs/11-decisions.md` как «решение разработчика, на утверждении у владельца».
- **Q2.** Что должно происходить с пользователем из F1: автоматическое частичное восстановление или явный сброс? Выбор принадлежит владельцу/координатору.
- Реакция «Каталог не настроен» в онбордированном профиле с F1 (на скриншоте `on1.png`) — ожидаема, без связи с дельтой (в debug-сборке нет ключа TMDB).

## Вне объёма (одной строкой)

- P3-3, P3-4 и P3-5 из REV-FIX-SS-2 (отравление транзакций другими ошибками черновика, липкость карантина, стек в логе карантина) не менялись — не пересматривались.
- Неверный хэш схемы в REV-sync-state (P3-1) не исправлен автором; к дельте не относится.

## Что не проверено

- Физическое ТВ (Google TV, 4K HDR) → A02, не проверено; все времена — эмулятор на x86-хосте.
- Живой Drive и обмен двух ТВ; совместимость с реальными пакетами в облаке (проверено только по diff и `SyncRuntimeProbe` с имитацией).
- Мутации автора M2–M4, M6, M8–M12 и мутация обработчика `AppContainer` не повторялись.
- Конец просмотра (`ended = true`) и сброс из внешнего плеера на эмуляторе не запускались — только по коду.
- Поведение UI избранного и настроек на БД из F1 — по коду (`FavoritesRepository.toggle` → `bookmarkError`, `SettingsRepository.setAll`); на эмуляторе проверен только онбординг.
- Откат на старую сборку (F3), реальные временные ошибки SQLite (только синтетические классы в `dbErrors`).
- Версии: JDK 21, Gradle 9.9.1 (по выводу сборки); остальные версии — по отчёту автора, мной не перепроверялись.

## Что добавлено в репозиторий

| Файл | Назначение |
| --- | --- |
| `app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/SyncReviewProbe.kt` | фаза `sharedWrite`: после `legacyLoss` и холодного старта вызывает `SharedData.set` и печатает класс исключения (воспроизводит F1) |
| `docs/agents/reviews/REV-FIX-SS-3.md` | этот отчёт |

Воспроизведение F1: `pm clear app.plasmatv.tv.debug`; `am instrument -w -r -e phase legacyLoss -e onboarded true app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.SyncReviewProbe`; `am start -W -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity`; через 6 с `-e phase sharedWrite` (ожидается `MissingRecoveryCopy`); для онбординга — тот же порядок с `-e onboarded false`, пройти шаги «Далее» → «Пропустить — настроить с нуля» → ввести имя → «Далее».
