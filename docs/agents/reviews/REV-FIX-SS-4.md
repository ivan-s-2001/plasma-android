# REV-FIX-SS-4 — ревью дельты FIX-SS-4 (F1, F2 из REV-FIX-SS-3)

Дата: 2026-12-06. Объект: коммит `bb0433d` («Recover shared sync state from damaged legacy databases», автор — Codex) поверх `d9c7c72`; дельта `2a76ede..bb0433d` минус влитый `d9c7c72`. Ревьюер — Claude `claude-sonnet-5-5`. Код продукта не менялся. `./gradlew --stop` не выполнялся, физический ТВ не трогался. Эмулятор — `tv34` на порту 5596, `-no-window`, завершён `adb -s emulator-5596 emu kill` (exit 0, `adb devices` пуст).

## Вердикт

**Merge (после одной дешёвой правки P2 — тест на восстановление PIN).** F1 и F2 из REV-FIX-SS-3 закрыты и воспроизведены как закрытые: старая БД с повреждённым состоянием без резервной копии восстанавливается атомарно в той же транзакции, материализованная история и профили сохраняются, повторного карантина при следующем старте нет, `sharedWrite` и онбординг проходят. Выжили три мутации, из них значима одна (потеря PIN профиля при восстановлении, F-1); есть P3 про текст статуса провайдера.

## Критерии приёмки

| Пункт | Статус | Где / чем проверено |
| --- | --- | --- |
| F1: БД, повреждённая до появления копии, не остаётся «читать/писать нельзя» | **выполнено** | `SharedSyncStore.kt:160–185` (ветка `copy == null` убрана `MissingRecoveryCopy`); tv34: `legacyLoss` → холодный старт → `sharedWrite: ok` |
| Восстановление атомарно | **выполнено** | все три вызова `readState` внутри транзакции (`SharedSyncStore.kt:49` `withTransaction`; `HistoryDatabase.kt:289` `@Transaction`; `WatchHistory.kt:290,297` `withTransaction`); карантин, `unlinkSyncProviders`, пересборка и `persistState` — один коммит или откат целиком; проба `atomicTail` ok |
| Данные материализованной истории не теряются | **выполнено** | `importHistory` читает `allProgress/allWatched/allTracks/allMappings/profiles`; `verifyLegacy`: `watched("tmdb:movie:41")` true и запись в `nonProgressRecords`; мутация M2 (без `importHistory`) ловится |
| Нет петли восстановления на каждом старте | **выполнено** | после `legacyLoss` и двух холодных стартов `Quarantining` в logcat — 0 при втором старте (`logcat -c` перед стартом); `persistState` при `previous.isEmpty()` пишет новую копию и `RECOVERY_COUNT`, `chunkIndex >= 0` снова читаем |
| Провайдеры честно «не подключено» | **частично** | ключи `sync.*-link.v3` и `sync.provider-status.v1` удаляются (`HistoryDatabase.kt:405`; M1 ловится); OneDrive/Яндекс — «Скоро», не подключены. Но текст статуса — F-2 |
| Проба `sharedWrite`, онбординг | **выполнено** | `sharedWrite: ok` при `onboarded=true` и `false`; онбординг на повреждённой БД: шаги 1–4 из 5 пройдены, профиль создан (запись общих данных работает) |
| F2: мутации ловятся | **выполнено** | M7 (без чтения состояния в `ProfileRepository.initialize`) и M3 (без карантина) валят `legacyProfileStartup`/`legacyLanguage`; охранные `catch (MissingRecoveryCopy)` удалены, класса `MissingRecoveryCopy` в коде нет |
| `docs/11` разделяет решение владельца и технические решения координатора | **выполнено** | `docs/11-decisions.md:10–11`: строка «решение владельца» — только 3 мин и немедленная выдача; строка «технические решения координатора» — блоки, журнал, карантин, автовосстановление |
| `docs/24` — ограничение отката | **выполнено** | `docs/24-sync-runtime.md`: «Известное ограничение — предыдущая сборка может не прочитать локальное состояние… `progressPendingSince`»; поле существует (`Protocol.kt:76`) |
| Схема Room v9 и wire v1 не тронуты | **выполнено** | `git diff 2a76ede..bb0433d -- app-tv/schemas core` пуст |

## Находки

### F-1. P2 | ПОДТВЕРЖДЕНО (мутация) | `SharedSyncStore.kt:227` | Восстановление PIN профиля новой строкой дельты ничем не проверяется
Сценарий: в дельте `importHistory` стал переносить `pin` (раньше всегда `null`) — для PIN-защищённого профиля восстановление после повреждения теперь не снимает PIN. Мутация `val pin: PinVerifier? = null` (вернуть прежнее поведение, PIN теряется) — все пробы tv34 (`sharedWrite`, `verifyLegacy`, `legacyProfileStartup`, `legacyLanguage`, `tail`, `atomicTail`) зелёные: «ВЫЖИЛА». Пробы сеют профиль через `legacyProfile().copy(revision = "materialized")` без PIN. Исправить: в `seedLegacyLoss` заводить профиль с PIN и проверять после восстановления, что `dao.profile(...).pin` не потерян (регрессия молча открывает профиль, который закрыт PIN). Ограничение: PIN в `ProfilePayload` уходит в общий журнал — это поведение прежних версий при обычной записи профиля, не новое.

### F-2. P3 | ВЕРОЯТНО | `GoogleSyncController.kt:66–67`, `SyncSettings.kt:148,285` | После автоматического восстановления на устройстве с сохранённым входом Google статус — «Хранилище синхронизации неисправно»
Сценарий: БД восстановлена (хранилище исправно, провайдер не привязан), учётные данные Google сохранены → `restoreConnection`: `!enabled && !route.linked() && quarantined()` → `error = STORAGE` → `SyncSettings.kt:148` показывает предупреждение «Хранилище синхронизации неисправно.» на каждом старте, пока пользователь не нажмёт «Включить синхронизацию» (`hasQuarantinedState()` остаётся true навсегда: отрицательные блоки не удаляются). Это противоречит `docs/24` («Провайдеры требуют явного повторного подключения») и честному состоянию «не подключено»/«Отключён». Не воспроизведено: на эмуляторе нет входа Google (по коду). Ветка добавлена коммитом `2730258` (до дельты), но дельта делает её штатным путём автовосстановления. Исправить: после автоматического восстановления показывать нейтральное «Синхронизация не подключена — подключите заново», а STORAGE оставлять для реальных ошибок хранилища.

### F-3. P3 | ПОДТВЕРЖДЕНО (мутация) | `SharedSyncStore.kt:181`, `:253` | Не покрыты: повышение значимой ревизии после восстановления и нечисловой `RECOVERY_COUNT`
M4 (убрать `dao.bumpRevision(SIGNIFICANT_REVISION)`) и M6 (вернуть `meta(RECOVERY_COUNT)?.toInt()`) — «ВЫЖИЛИ»: ни проба, ни JVM-тест не проверяют ни ревизию после восстановления, ни `toIntOrNull`. Влияние малое: M4 теряет только внеочередной обмен; M6 — краш `NumberFormatException` при мусоре в метаданных. Исправить: проверка `significantRevision` в `verifyLegacy` и фаза с мусорным `RECOVERY_COUNT`.

## Прогоны

| Команда | Код | Время | Результат |
| --- | ---: | ---: | --- |
| `./gradlew :core:sync:test --rerun :app-tv:testDebugUnitTest --rerun :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest --offline` | 0 | 15 с (часть из кеша) | 33 теста ядра + 502 теста приложения, 0 падений/пропусков (подсчёт по `build/test-results`); обе сборки прошли |
| Пробы на tv34:5596: `legacyLoss(onboarded=true)` → холодный старт → `sharedWrite`, `verifyLegacy`, холодный старт → `sharedWrite`, `verifyLegacy`, `tail`, `legacyProfileStartup`, `legacyLanguage`, `atomicTail`; затем `onboarded=false` → холодный старт → `sharedWrite`, `verifyLegacy` | 0 | ≈28 с | все `INSTRUMENTATION_CODE: -1`; logcat: `W HistorySync: Quarantining unreadable sync state (JsonDecodingException): no usable recovery copy, restoring local history and profiles only. Sync providers require reconnection.`; при втором холодном старте `Quarantining` — 0 |
| Онбординг на `onboarded=false`: `input keyevent` (foreground проверялся перед каждой клавишей) | — | — | шаг 1 «Язык» → 2 «Уже пользуетесь Plasma?» (Google Диск, OneDrive/Яндекс/Plasma Sync — «Скоро») → «Пропустить» → 3 профиль, имя введено → «Далее» → шаг 4 «Откуда воспроизводить торренты». Шаг 5 и «Начать смотреть» не проходились |

## Мутации

Все мутации применены по одной в `SharedSyncStore.kt` (M7 — `ProfileRepository.kt`), собраны, установлены, пробы прогнаны, откат `git checkout -- <файл>`.

| # | Мутация | Результат |
| --- | --- | --- |
| M1 | убран `dao.unlinkSyncProviders()` | `verifyLegacy` Check failed — поймана |
| M2 | `importHistory` заменён пустым `SyncState` | `verifyLegacy` Check failed — поймана |
| M3 | убран `dao.quarantineChunks()` | `verifyLegacy`, `legacyProfileStartup`, `legacyLanguage` Check failed — поймана |
| M4 | убран `dao.bumpRevision(SIGNIFICANT_REVISION)` | **ВЫЖИЛА** (F-3) |
| M5 | `pin = null` при импорте профилей | **ВЫЖИЛА** (F-1) |
| M6 | `meta(RECOVERY_COUNT)?.toInt()` вместо `toIntOrNull` | **ВЫЖИЛА** (F-3) |
| M7 | `ProfileRepository.initialize` без `shared.core.nonProgressRecords()` | `legacyProfileStartup` Check failed — поймана |

Итог: 4 из 7 поймано. JVM-тестов, упоминающих карантин/`readState`, нет — вся защита этой логики держится на пробах tv34.

## Честность отчёта автора (`docs/agents/reports/FIX-SS-2.md`, раунд 3)

| Заявление | Факт |
| --- | --- |
| 33 + 502 теста, 0 падений | подтверждено (33 + 502) |
| `sharedWrite`, `verifyLegacy`, новые пробы, `atomicTail` проходят | подтверждено |
| «Мутанты (убрано чтение состояния / язык) проваливают обе пробы» | подтверждено для `initialize` (M7); для языка косвенно через M3 |
| Лог указывает на отсутствие копии и необходимость повторного подключения | подтверждено, текст дословно в logcat |
| «Провайдеры требуют явного повторного подключения» | привязки удалены; но UI показывает «Хранилище неисправно» (F-2) |
| Живой Drive, откат APK, физический ТВ не проверялись | согласуется |

## Вопросы и вне объёма

- Q1 (остаётся из REV-FIX-SS-3). В репозитории по-прежнему нет первоисточника подтверждения владельцем числа «3 мин»; запись `docs/11-decisions.md:10` принята по формулировке задания ревью.
- Вне объёма: при потере повреждённых блоков теряются tombstone'ы удалений — удалённые записи могут вернуться при повторном подключении; `docs/24` фиксирует «считаются потерянными».

## Что не проверено

Шаг 5 онбординга и «Начать смотреть» (интерактивное прохождение остановил недоступный фокус поля имени; шаги 1–4 с записью профиля пройдены, `sharedWrite` после этого ok). Реальный вход Google и текст статуса провайдера (F-2 — по коду). Откат на предыдущий APK. Физический ТВ → A02, не проверено.
