# REV-TV-BUG-1: ревью исправления ошибки с ТВ (синхронизация, вход Google)

> **Дата:** 2026-12-14  
> **Ветка:** `contributor/tv-bug-1-google` (`2209c992`) против `main` (`git diff main...HEAD`, 23 файла, +533/−78)  
> **Автор:** Codex · **Задание:** `.orchestration/queue/93-tv-bug-1.md` · **Отчёт автора:** [TV-BUG-1.md](../reports/TV-BUG-1.md)

## 1. Вердикт

**merge после правок** — основное исправление B2-восстановления и восстановления входа Google корректно, но в `SwitchWatcher.kt:87` осталось создание неподтверждённого ожидания `waiting(cloud, null)` при не-auth ошибках сравнения (P1), а мутация M2 выжила из-за отсутствия регрессионных тестов на сохранённый `INITIAL_CHOICE_REQUIRED`, чужую группу после сохранённой паузы и сохранение локальных удалений при импорте старого формата (P1).

## 2. Критерии приёмки

| Пункт контракта / риска | Статус | Файл и строки |
| --- | --- | --- |
| Перепроверка сохранённых пауз (`GENERATION_CONFLICT`/`BOOTSTRAP_REQUIRED`) только для файловых маршрутов, без тихого слияния подтверждённой чужой группы | Выполнено (в коде), тест неполный (см. P1-2) | `SyncRuntime.kt:162`, `SyncScheduler.kt:127-130`, `CloudFolderDestination.kt:170-178`, `RouteConnection.kt:283` |
| Импорт старого формата той же группы не теряет локальные правки и удаления | Выполнено (в коде), тест без проверки удалений (см. P1-2) | `SyncDestination.kt:77-82`, `SyncCore.kt:313-403`, `ReviewB2RelogProbeTest.kt:77-97` |
| Ожидание без подтверждённой группы больше не создаётся | **Частично** (убрано для `AUTHORIZATION`, осталось для остальных ошибок — см. P1-1) | `SwitchWatcher.kt:80-89` |
| «Нужен вход»: `invalid_grant` / HTTP 4xx при refresh → `reauthRequired`; временные ошибки (`408`, `429`, `5xx`, `rate_limit_exceeded`, сеть/таймаут) сохраняют грант | Выполнено | `GoogleOAuth.kt:38-46`, `DeviceAuthSession.kt:94-108`, `GoogleOAuthTransportTest.kt:82-101` |
| «Нужен вход в Google» виден в настройках и в обязательном окне, кнопки «Войти снова» и «Отключить это облако» | Выполнено (с оговоркой после повторного входа в чужую группу — см. P2-1) | `SyncSettings.kt:385-489`, `SyncSwitchPrompt.kt:74-215`, `SwitchPromptLayout.kt:14-30`, `sync_strings.xml` (RU/EN) |
| «Отключить это облако» не меняет ни один набор, забывает грант на этом ТВ и закрывает окно | Выполнено | `CloudSyncController.kt:285-294`, `GoogleDriveProvider.kt:23`, `SwitchWatcherTest.kt:233-251` |
| Повторный вход заново определяет активную группу (своя группа → молча, чужая → вопрос) | Выполнено | `SignInSession.kt:20-50`, `CloudSyncController.kt:118-146`, `SwitchWatcherTest.kt:209-231` |
| Оценка риска данных для сборки `f2d39c1e` первым разделом отчёта | Выполнено | `docs/agents/reports/TV-BUG-1.md:3-13` |
| Документация обновлена точечно, якоря и ссылки целы | Выполнено | `docs/14-sync.md:66`, `docs/22-sync-contract.md:137`, `docs/26-google-oauth.md:24,38` |

## 3. Находки

### P1-1 | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt:84-89`

- **Сценарий → результат:** Маршрут стоит на паузе с `INITIAL_CHOICE_REQUIRED` (или `GENERATION_CONFLICT`/`BOOTSTRAP_REQUIRED` для Plasma Sync), `SwitchWatcher.episode(cloud)` вызывает `cloud.controller.waitingQuestion()`, а запрос к облаку падает с не-auth ошибкой (`TEMPORARY_FAILURE`, `TIMEOUT`, `QUOTA`, `STORAGE`, `IOException` или `OFFLINE`). Ветка `else waiting(cloud, null)` на строке 87 по-прежнему создаёт `DatasetSwitchPrompt.Waiting` с `group = null` и `initialError = null`. При доступной сети (`online == true`) модальное окно открывается в `Phase.ASKING` («Какие данные оставить?») без подтверждённой группы и без кнопки «Продолжить без синхронизации»; любое нажатие сначала бросает `SyncFailure(SyncError.STALE_CHOICE)` (`SwitchWatcher.kt:108`) и при повторном сбое сравнения показывает общую ошибку «Не удалось применить выбор». Кроме того, `group = null` отрывает маршрут от группировки с другими облаками той же группы (`DatasetSwitchPrompt.kt:198`).
- **Свидетельство:**
  ```kotlin
  // app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt:84-89
  } catch (e: Exception) {
      if (cloud.controller is CloudSyncController && (e as? SyncFailure)?.reason == SyncError.AUTHORIZATION)
          signIn(cloud)
      else waiting(cloud, null)
  }
  replace(cloud.key, waiting)
  ```
- **Что исправить:** Не создавать `Waiting` с `group = null` при сбое `waitingQuestion()` в `episode()` (или явно различать недоступность сети/временный сбой и подтверждённую смену группы так, чтобы окно «Какие данные оставить?» не показывалось без подтверждённой группы и не приводило к гарантированному `STALE_CHOICE` при нажатии). Добавить юнит-тест на не-auth ошибку сравнения в `SwitchWatcherTest`.

### P1-2 | ПОДТВЕРЖДЕНО | `core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncScheduler.kt:127-130`, `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/sim/ReviewB2RelogProbeTest.kt:77-97`

- **Сценарий → результат:** Мутация M2 — добавление `SyncError.INITIAL_CHOICE_REQUIRED` в набор перепроверяемых ошибок в `SyncScheduler.kt:128` — **выжила** при прогоне `:core:sync:test`, `ReviewB2RelogProbeTest` и `SwitchWatcherTest` (`exit 0`). Если на старте без сети сбросить сохранённую паузу `INITIAL_CHOICE_REQUIRED`, воркер перейдёт в `WAITING_NETWORK` вместо `PAUSED(INITIAL_CHOICE_REQUIRED)`, и обязательный вопрос исчезнет до появления сети. Кроме того, в тестах нет проверок на два критических инварианта из приёмки:
  1. сохранённая пауза `GENERATION_CONFLICT`/`BOOTSTRAP_REQUIRED` при **чужой группе** в облаке должна перевести маршрут в `PAUSED(INITIAL_CHOICE_REQUIRED)` без слияния и без изменения локальных данных;
  2. импорт старого формата той же группы сохраняет **локальное удаление** (tombstone) поверх более старой записи в облачном журнале (сейчас `ReviewB2RelogProbeTest` проверяет только добавление новой локальной записи `local-only`).
- **Свидетельство:** Мутация M2 (`state.error in setOf(BOOTSTRAP_REQUIRED, GENERATION_CONFLICT, INITIAL_CHOICE_REQUIRED)`) → `./gradlew :core:sync:test :providers:sync:google-drive:test --tests '*ReviewB2RelogProbeTest' :app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*'` завершился с кодом `0` (`BUILD SUCCESSFUL in 13s`).
- **Что исправить:** Добавить регрессионные тесты: (а) сохранённый `INITIAL_CHOICE_REQUIRED` не сбрасывается при восстановлении (в т.ч. без сети); (б) сохранённый `GENERATION_CONFLICT` и `BOOTSTRAP_REQUIRED` с чужой группой в облаке завершается `INITIAL_CHOICE_REQUIRED` без слияния; (в) импорт старого формата той же группы сохраняет локальные удаления.

### P2-1 | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt:385-387`, `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt:50-54`

- **Сценарий → результат:** Если маршрут был присоединён и во время работы встал в `status = ProviderStatus(phase = PAUSED, error = AUTHORIZATION)`, а пользователь выполнил «Войти снова» (`auth.phase` стал `AUTHORIZED` с новым `credentialId`), после чего `post-login connect()` не переприсоединил воркер (либо обнаружил чужую группу и вернул `INITIAL_CHOICE_REQUIRED`, либо упал по сети/таймауту с `OFFLINE`/`TIMEOUT`), старый статус воркера `PAUSED(AUTHORIZATION)` остаётся в `SyncRuntime.status`:
  - В `SyncSettings.kt:385-387` функция `cloudNeedsSignIn` возвращает `true` даже при `auth == AUTHORIZED` и `setupError == INITIAL_CHOICE_REQUIRED`; в результате настройки показывают «Нужен вход в Google» и кнопку «Войти снова» (приоритет выше `needsChoice` на строках `403`, `469`), хотя пользователь уже вошёл и нужен выбор данных.
  - В `SwitchWatcher.kt:52-53` при временном сбое `post-login connect()` (`error = OFFLINE`) ветка `status.phase == PAUSED && status.error == AUTHORIZATION` остаётся истинной, и обязательное окно продолжает требовать «Нужен вход в Google» после успешного входа.
- **Свидетельство:**
  ```kotlin
  // SyncSettings.kt:385-387
  internal fun cloudNeedsSignIn(auth: ProviderAuthPhase, error: SyncError?, status: ProviderStatus?): Boolean =
      auth == ProviderAuthPhase.REAUTH_REQUIRED || error == SyncError.AUTHORIZATION ||
          (status?.phase == ProviderPhase.PAUSED && status.error == SyncError.AUTHORIZATION)
  ```
  При новом `credentialId` `CloudSyncController.signIn` намеренно не ставит старый маршрут на паузу до завершения `authorize()` (`CloudSyncController.kt:125-128`), а `connect()` вызывает `attach()` только при тихом подключении, но не при возврате `DatasetChoice` или исключении.
- **Что исправить:** После получения нового гранта не трактовать устаревший `PAUSED(AUTHORIZATION)` от прежнего `credentialId` как «Нужен вход» (например, при `error == INITIAL_CHOICE_REQUIRED` в `SyncSettings` показывать выбор данных, а при успешном получении нового гранта сбрасывать/отсоединять устаревший `PAUSED(AUTHORIZATION)` маршрут).

## 4. Прогоны (2026-12-14)

| Команда | Код выхода | Время | Ключевой вывод |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | `0` | 11 с | `BUILD SUCCESSFUL`, 229 actionable tasks (98 executed, 131 from cache) |
| `./gradlew :providers:sync:google-drive:test --tests '*ProductB2ReliabilityTest*' --tests '*ProductB2TrafficTest*' --rerun-tasks --info` | `1`* | 6 мин 53 с | Все 10 000 сидов B2 и трафик прошли без ошибок утверждений: `Product B2 seeds=10000 elapsedMs=393909 permittedUnsentBeforeReinstall=52086`, `cloud=0/1 idle=7203 delta=9031..15105 full=1260947..1264999`. *Задача Gradle упала на финализации `in-progress-results-generic.bin` из-за параллельного запуска калибровки в том же модуле. |
| `PLASMA_SYNC_SIM_CALIBRATE=1 ./gradlew :providers:sync:google-drive:test --tests '*LegacyReliabilityCalibrationTest*' --rerun-tasks --info` | `1` (ожидаемо красный) | 3 мин 4 с | `legacy seeds=10000 elapsedMs=167581 findings={P0-3=6760, P0-2=665, final-oracle=779, enrollment=847, P0-1=13} missing=[]` — все три калибровочных класса P0-1/P0-2/P0-3 пойманы. |

## 5. Мутации

Все мутации выполнялись по одной и откатывались через `git checkout -- <файл>`; итоговый `git status --short` пуст.

| # | Файл и мутация | Тестовый прогон | Результат |
| --- | --- | --- | --- |
| M1 | `SyncScheduler.kt:128`: убрать `GENERATION_CONFLICT` из перепроверяемых ошибок | `:providers:sync:google-drive:test --tests '*ReviewB2RelogProbeTest'` | **ПОЙМАНА** (`ReviewB2RelogProbeTest > an upgraded TV migrates its legacy cloud after a saved journal conflict`, 2 с) |
| M2 | `SyncScheduler.kt:128`: добавить `INITIAL_CHOICE_REQUIRED` в перепроверяемые ошибки | `:core:sync:test`, `ReviewB2RelogProbeTest`, `SwitchWatcherTest` | **ВЫЖИЛА** (`exit 0`, 13 с → находка **P1-2**) |
| M3 | `GoogleOAuth.kt:45`: убрать ветку `rate_limit_exceeded -> QUOTA`, всегда бросать `REAUTH_REQUIRED` | `:providers:sync:google-drive:test --tests '*GoogleOAuthTransportTest*'` | **ПОЙМАНА** (`GoogleOAuthTransportTest > refreshRejectionsRequireLoginButTransientFailuresKeepTheirCategory`, 3 с) |
| M4 | `SwitchWatcher.kt:50`: убрать `error == SyncError.AUTHORIZATION -> Wait.SIGN_IN` | `:app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*'` | **ПОЙМАНА** (3 теста в `SwitchWatcherTest`, 44 с) |
| M5 | `CloudSyncController.kt:292`: убрать `mutableError.value = null` в `signOut()` | `:app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*'` | **ПОЙМАНА** (`SwitchWatcherTest > authorization failure during an answer allows disconnect without replacing data`, 24 с) |

## 6. Визуальная проверка

Проверены скриншоты автора `/tmp/tvbug1-avd/google-reauth-login.png` и `/tmp/tvbug1-avd/google-reauth-disconnect.png` (1920×1080) в сравнении с окном `DatasetSwitchModal` и дизайн-системой (`docs/design/18-design-system.md`):
- Сетка, фон `Surface1`, скругление `PlasmaShape.Lg`, ширина `PlasmaSize.Dialog`, затемнение `PlasmaScrim.DialogDim` — соответствуют действующему окну, литералов `Color(0x…)` и `.dp` в диффе нет.
- На обоих снимках ровно один видимый фокус: сначала на «Войти снова», после DPAD_DOWN — на «Отключить это облако».
- Самая длинная русская надпись «Отключить это облако» и заголовок «Нужен вход в Google» помещаются в одну строку без обрезки и наложений.
- Лишней общей ошибки «Не удалось применить выбор…» нет.
- Скриншот состояния `signingIn = true` (встроенная `CloudAuthorizationPanel` внутри `DatasetSwitchModal` с QR и кнопкой «Отмена») отсутствует (покрыт только JVM-фикстурой).

## 7. Честность отчёта автора

| Заявление в `docs/agents/reports/TV-BUG-1.md` | Факт |
| --- | --- |
| Гейт `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` зелёный, 229 задач | Подтверждено (exit 0, 229 задач). |
| Лог ТВ от 2026-12-14 21:16 показывает восстановление Google/Яндекс/OneDrive, HTTP 400 от `oauth2.googleapis.com`, `question from metadata` для Яндекса с 49 пакетами и установку маршрута Яндекса | Подтверждено по `.orchestration/tv-logs/tv8-2026-12-14-2116.log` (строки 2733–2852). |
| «Если сравнение падало, наблюдатель создавал ожидание без подтверждённой группы... Для файловых маршрутов такие сохранённые паузы теперь перепроверяет воркер» | Частично: ветка `else waiting(cloud, null)` в `SwitchWatcher.kt:87` осталась для всех не-auth ошибок сравнения (см. P1-1). |
| Скриншоты `/tmp/tvbug1-avd/google-reauth-login.png` и `google-reauth-disconnect.png` существуют, «Отключить это облако» помещается в строку | Подтверждено просмотром PNG. |
| Коммиты кода `ca87829c`, `315d293d`, `cad9c064` | Подтверждено (`git log main..HEAD`). |

## 8. Вопросы и вне объёма

- **Вопрос:** Должно ли состояние `signingIn = true` в `DatasetSignInRecovery` (`SyncSwitchPrompt.kt:180-185`) также отображать «Отключить это облако» под QR-кодом и кнопкой «Отмена» или лучше скрывать её во время показа QR? Поведения не ломает, но визуально на 1080p с QR высота диалога не проверялась скриншотом.
- **Вне объёма:** В начале лога ТВ (`tv8-2026-12-14-2116.log:1-336`) видны старые падения от 12-06 `SQLiteBlobTooBigException` — к эпизоду 12-14 21:16 и данному диффу не относятся.

## 9. Что не проверено

- Эмулятор `tv34` и `GoogleOAuthProbe` (запрет задачи: «Эмулятор НЕ запускать»).
- Реальные ТВ владельца, реальные облака, фактический режим Google OAuth (`Testing` vs `In production`) и обновление поверх релизного APK владельца (→ A02, не проверено).
- Поведение OneDrive и Яндекс Диска при HTTP 4xx на refresh (изменения в `GoogleOAuth.kt` затрагивают только Google).
