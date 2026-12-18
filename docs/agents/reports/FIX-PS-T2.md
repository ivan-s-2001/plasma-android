# FIX-PS-T2 — правки по ревью Plasma Sync T2

Дата: 2026-12-07. Ветка `contributor/w12-pst2`. Основание: [REV-PS-T2](../reviews/REV-PS-T2.md).

## Сделано

| Коммит | Что |
| --- | --- |
| `a68a403` | Завершено начатое слияние `contributor/w12-pst1`, разрешены 4 конфликта |
| `62a1d88` | PST2-1 (P1): тесты на M2–M5 |
| `f742141` | PST2-2 (P2): реестр данных v1 |
| `4dff6bc` | `git merge main`, без конфликтов |

### Разрешение конфликтов w12-pst1

- `SettingsRepository.kt`: сохранены ключи обеих веток (`PLASMA_*` и `ENGINE_*`), в том числе в `SettingKeys.ALL`.
- `AppContainer.kt`: провайдер без флага сборки (T2), `PlasmaSyncDiscovery` получает `plasmaSyncProvider::check` (T1).
- `docs/10-roadmap.md`, `docs/24-sync-runtime.md`: объединены тексты обеих веток; в 24 абзац про Room взят из T1 (новее), абзац про watcher — из T2.

### PST2-1

- `PlasmaSyncSecretGuardTest`: вызывает настоящие `SettingsRepository.setAll` и `setRemote` с паролем и токеном. Экземпляр создаётся без конструктора (`sun.misc.Unsafe`), потому что Robolectric в проекте нет: без guard метод обращается к отсутствующему хранилищу и падает не `IllegalArgumentException`. Тест опирается на имя поля `ioDispatcher`.
- `PlasmaConnectionReasonTest`: все ветви статуса. Маппинг вынесен в функцию `plasmaConnectionReason` в `ApplicationSettingsStore.kt`, поведение не менялось.
- `SyncSchedulerTest.failedExchangeStopsWatcherUntilRetrySucceeds`: watcher отменяется после обмена с ошибкой и перезапускается после успешного повтора.
- `PlasmaSyncTest.quietLongPollKeepsWatching`: ответ 204 без тела не завершает `watchChanges`.

### PST2-2

В [«Реестр данных v1»](../../22-sync-contract.md#реестр-данных-v1) добавлены строки `sync.plasma.url` и токена устройства; обновлена дата в шапке.

## Повтор мутаций

Мутации по одной поверх коммита с тестами, после каждой файл восстановлен.

| Мутация | Задача Gradle | Код выхода, время | Упавшие тесты |
| --- | --- | --- | --- |
| M2: убраны оба `require` | `:app-tv:testDebugUnitTest` | 1, 22 с | оба теста `PlasmaSyncSecretGuardTest` (513 / 2) |
| M2: только `setRemote` | то же | 1, 8 с | `setRemoteRejectsPlasmaPasswordAndToken` |
| M2: только `setAll` | то же | 1, 7 с | `setAllRejectsPlasmaPasswordAndToken` |
| M3: переставлены `invalidCredentials` и `unreachable` | то же | 1, 7 с | `authorizedFollowsTheRoute` |
| M4: `updateWatcher(true)` | `:core:sync:test` | 1, 4 с | `failedExchangeStopsWatcherUntilRetrySucceeds` (36 / 1) |
| M5: убран `if (bytes.isEmpty()) continue` | `:providers:sync:plasma-sync:test` | 1, 4 с | `quietLongPollKeepsWatching` (13 / 1) |

## Проверки после `git merge main`

| Команда | Код выхода, время | Результат |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0, 110 с | BUILD SUCCESSFUL; по XML 875 тестов, 0 failures, 0 errors, 5 skipped; часть задач из кеша (61 executed, 55 from cache, 89 up-to-date) |
| `pnpm --dir remote-web test` | 0, 11 с | 26 файлов, 365 тестов |
| `./gradlew :app-tv:assembleDebugAndroidTest` | 0, 15 с | probe компилируются |
| `PLASMA_SYNC_TEST_BINARY=/tmp/opencode/pst2-server ./gradlew :providers:sync:plasma-sync:test --rerun` | 0, 7 с | 13 тестов, 0 skipped; бинарник Go-сервера собран ревьюером, заново не пересобирался |
| `python3 docs/agents/check-links.py docs/22-sync-contract.md` | 0 | без вывода |
| `git diff --check main HEAD` | 0 | без вывода |

Версии: Node 24.15.0, pnpm 12.5.1; JDK и Gradle — из проекта, не менялись.

## Не проверено

- Эмулятор `tv34`: `adb devices` пуст, эмулятор не запускался; `PlasmaSyncProbe` и прочие probe только скомпилированы.
- Физический ТВ → A02, не проверено.

## Риски

- Предупреждения lint не разбирались: задача завершается с кодом 0.
- Неотслеживаемые `node_modules/`, `package.json`, `pnpm-lock.yaml` в корне были до работы, не тронуты и не закоммичены.

## Изменённые файлы (сверх слияний)

- `app-tv/src/main/kotlin/app/plasmatv/tv/remote/settings/ApplicationSettingsStore.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/PlasmaSyncSecretGuardTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/remote/settings/PlasmaConnectionReasonTest.kt`
- `core/sync/src/test/kotlin/app/plasmatv/core/sync/SyncSchedulerTest.kt`
- `providers/sync/plasma-sync/src/test/kotlin/app/plasmatv/providers/sync/plasmasync/PlasmaSyncTest.kt`
- `docs/22-sync-contract.md`
- `docs/agents/reports/FIX-PS-T2.md`
