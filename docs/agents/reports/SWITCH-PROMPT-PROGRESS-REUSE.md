# SWITCH-PROMPT-PROGRESS-REUSE

Дата: 2026-12-15. Ветка: `switch-prompt-progress-reuse` (от `main` `09ad1c59`).

## Что сделано

1. **Единое окно `DatasetChoiceSheet` в настройках и в обязательном модальном окне:**
   - В `OptionSheet`, `LazyOptionSheet` и `OptionSheetFrame` (`ui/design/.../Panels.kt`) добавлен параметр `alignment: Alignment = Alignment.CenterEnd` (в настройках по умолчанию справа, в обязательном окне передаётся `Alignment.Center`).
   - В `DatasetSwitchQuestion` → `DatasetSwitchPrompt.Waiting` → `DatasetSwitchPrompt.State` пассивно проброшены даты наборов `localDateMs` и `cloudDateMs` из `CloudSyncController.waitingQuestion()` и `PlasmaSyncController.waitingQuestion()` (без выдумывания дат: если дата неизвестна, остаётся `null` → «без даты»).
   - `DatasetChoiceSheet` расширен параметрами обязательного вопроса (`alignment`, `onDismiss: (() -> Unit)?`, `subtitleOverride`, `showRetryWithChoice`, `focusRetry`, `extraActionLabel`, `onExtraAction`) и показывает единую строку статуса передачи (`transferStatusRes`: `provider.connecting` до первых чисел, `R.string.sync_download_progress` «Загружаем данные N из M» при появлении `TransferProgress`).
   - В `SyncSwitchPrompt.kt` удалены собственный `Canvas`-спиннер, `delay(60_000)`, состояние `signInTimedOut`, дублирующая разметка вопроса (собственные кнопки «Взять из облака» / «Оставить этого ТВ» и `Footnote`), а также неиспользуемые строки `sync_switch_loading_timeout`, `sync_switch_loading`, `sync_switch_body`, `sync_switch_cloud*`, `sync_switch_local*`, `sync_switch_retry` (RU/EN).
2. **Завершение без 60-секундного таймаута, ошибка и отмена:**
   - Из `DatasetSwitchPrompt.apply()` удалён искусственный `withTimeout(APPLY_TIMEOUT_MS)` (60 с); применение завершается по реальному результату `apply`, ошибке транспорта (`SocketTimeoutException` → `SyncError.TIMEOUT`, `IOException` → `SyncError.OFFLINE`) или отмене корутины.
   - В `SignInSession` / `CloudSyncController` добавлен `cancelPostLoginConnect()` (отменяет пост-авторизационное подключение по кнопке «Отмена», не затрагивая `cancelSignIn()` при закрытии панели QR).
   - После входа в `DatasetSignInRecovery` (`waitForNewGrant = true` сохранён) сразу открывается центрированный `DatasetChoiceSheet` с реальным `controller.downloadProgress`, кнопкой «Отмена» (возвращает к «Войти снова», не закрывая обязательный вопрос), а при ошибке контроллера — локализованным текстом ошибки (`cloudSyncErrorRes`) и «Повторить».
   - На шаге выбора наборов в модальном окне кнопка закрытия скрыта (`onDismiss = null`), «Назад» окно не закрывает, без сети показывается «Продолжить без синхронизации», при нескольких облаках группы их названия выводятся в подзаголовке.
   - Исправления прошлого круга (`REV-SWITCH-PROMPT-LOADING.md`, `-2.md`) сохранены: `waitForNewGrant = true`, фокус не теряется (`Отмена` / `Повторить` / `Войти снова`, `runCatching { requestFocus() }`), окно загрузки не пропадает при обновлении `SwitchWatcher`.
3. **Тесты и отладочный стенд:**
   - В `DatasetSwitchPromptTest` тест 60-с таймаута заменён на виртуальный 5-минутный тест (`longApplyExceedingFiveMinutesStaysWorkingWithProgressAndCompletes`), тест транспортного таймаута (`transportTimeoutFailsWithTimeoutAndRetryCanSucceed`) и тест проброса дат (`waitingDatesPassThroughToStateWithoutFabrication`).
   - В `SyncSwitchPromptLayoutTest` добавлены тесты `transferStatusRes`, виртуального 5-минутного сценария `DataChoiceState` (растущий `N из M`, ошибка → повтор, отмена), целевых фокусов `recoveryFocusTarget` и отсутствия `Canvas` / `delay(60_000)` / `signInTimedOut` / `sync_switch_loading_timeout`.
   - В `SignInSessionTest` добавлен тест `cancelConnected aborts post-login connect while cancel keeps it alive`.
   - Для детерминированного сравнения на эмуляторе (под `BuildConfig.DEBUG`) добавлен extra `plasmatv.debug.transfer_progress` (`connecting`, `N/M`, `choice`, `off`).

## Прогоны и проверки

| Дата/время (+05) | Команда / стенд | Код выхода | Время | Ключевой вывод |
| --- | --- | --- | --- | --- |
| 2026-12-15, 13:30 | `./gradlew :ui:design:compileDebugKotlin :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SwitchWatcherTest*'` | 0 | 1m 10s | `BUILD SUCCESSFUL` (шаг 1: выравнивание + даты) |
| 2026-12-15, 13:31 | Красный тест `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*'` | 1 | 3s | `longApplyExceedingFiveMinutesStaysWorkingWithProgressAndCompletes FAILED` до снятия `withTimeout(60_000L)` |
| 2026-12-15, 13:31 | Зелёный тест `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*'` | 0 | 6s | `BUILD SUCCESSFUL` после снятия `withTimeout(60_000L)` |
| 2026-12-15, 13:34 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*SwitchWatcherTest*' --tests '*CloudSignInSharedPanelTest*' --tests '*DebugSwitchScenarioTest*' --tests '*GoogleDataChoiceTest*' --tests '*SignInSessionTest*'` | 0 | 12s | `BUILD SUCCESSFUL` |
| 2026-12-15, 13:34 | `git diff main -- '*.kt' \| grep -E '^\+.*(Color\(0x\|\.dp\b)'` | 0 | <1s | Литералов `Color(0x…)` и `.dp` нет |
| 2026-12-15, 13:35 | Мутации M1 (`withTimeout(60_000L)`), M2 (`delay(60_000)`), M3 (игнор `progress.total`) | 1 / 1 / 1 | 23s | Все 3 мутации убиты тестами, файлы откачены |
| 2026-12-15, 13:36–13:39 | Эмулятор `tv34` (API 34, `-s emulator-5632`, headless `-no-window -no-snapshot`) | 0 | — | Сняты 7 кадров (модальное RU/EN подключение, RU/EN `3 из 12`, выбор RU; настройки RU подключение, `3 из 12`, выбор). Содержимое модального окна и настроек совпадает на всех трёх этапах; `BACK` не закрывает окно выбора; `AndroidRuntime:E` пуст; эмулятор остановлен `adb -s emulator-5632 emu kill`, `adb devices -l` пуст |
| 2026-12-15, 13:40 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 0 | 1m 38s | `BUILD SUCCESSFUL` (полный гейт) |

## Кадры сравнения (`docs/agents/reports/switch-prompt-progress-reuse/`)

- [modal-ru-connecting.png](switch-prompt-progress-reuse/modal-ru-connecting.png) vs [settings-ru-connecting.png](switch-prompt-progress-reuse/settings-ru-connecting.png) — «Google Диск», «Подключаем Google Диск…», «Отмена» (по центру vs справа).
- [modal-en-connecting.png](switch-prompt-progress-reuse/modal-en-connecting.png) — "Google Drive", "Connecting Google Drive…", "Cancel".
- [modal-ru-progress.png](switch-prompt-progress-reuse/modal-ru-progress.png) vs [settings-ru-progress.png](switch-prompt-progress-reuse/settings-ru-progress.png) — «Google Диск», «Загружаем данные 3 из 12», «Отмена» (по центру vs справа).
- [modal-en-progress.png](switch-prompt-progress-reuse/modal-en-progress.png) — "Google Drive", "Downloading data 3 of 12", "Cancel".
- [modal-ru-choice.png](switch-prompt-progress-reuse/modal-ru-choice.png) vs [settings-ru-choice.png](switch-prompt-progress-reuse/settings-ru-choice.png) — «Какие данные оставить?», оба набора, сноска; в модальном окно по центру, без кнопки «Отмена», фокус на «Данные из Google Диска».

## Что НЕ проверено

- Реальный Google OAuth и чтение реального Google Диска с большой историей (реальные облака и аккаунты по правилам не трогались).
- Физические телевизоры (`<адрес ТВ>`, `<адрес ТВ>`) и читаемость с дивана → A02, не проверено.

## Изменённые файлы

- `ui/design/src/main/kotlin/app/plasmatv/design/Panels.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchController.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SignInSession.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/DatasetChoiceSheet.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SwitchPromptLayout.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/MainActivity.kt`
- `app-tv/src/main/res/values/sync_strings.xml`
- `app-tv/src/main/res/values-en/sync_strings.xml`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SignInSessionTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPromptLayoutTest.kt`
- `docs/agents/reports/SWITCH-PROMPT-PROGRESS-REUSE.md` + `docs/agents/reports/switch-prompt-progress-reuse/*.png`

## FIX (REV-SWITCH-PROMPT-PROGRESS-REUSE)

Дата: 2026-12-15. Закрыты все замечания [REV-SWITCH-PROMPT-PROGRESS-REUSE.md](../reviews/REV-SWITCH-PROMPT-PROGRESS-REUSE.md):

- **P2-2 (основа):** удалены дублирующие `loadingAfterSignIn`, `recoveryError`, `retryJob` и ручная классификация исключений из `SyncSwitchPrompt.kt`. В `DataChoiceState` добавлен опциональный callback `onCancel` (сохраняя текущий `progress` при перезапуске `run`), а обязательное окно переиспользует `DataChoiceState` через `switchRecoveryDataChoice(...)` и единый адаптер `switchModalSheetModel(...)` в один вызов `DatasetChoiceSheet`.
- **P1-1:** в `SwitchWatcher.kt` ветка `Wait.REFRESHING` удерживает ожидание восстановления при ошибке после нового grant (`error != null && !controller.enabled.value`), не закрывая обязательное окно; в `DatasetSwitchPrompt.dispatch` разрешён `ContinueOffline` при `needsSignIn`; `DatasetChoiceSheet` показывает `extraActionLabel` («Продолжить без синхронизации») и на шаге `choice == null`. Повторный `AUTHORIZATION` завершается через `DataChoiceState` + `finally { prompt.endLoading(question) }` в `Phase.FAILED` без зависания в `WORKING`. В `SwitchWatcherTest` обновлён тест на `TIMEOUT` и добавлен тест на повторный `AUTHORIZATION` через цепочку `controller → watcher → DatasetSwitchPrompt → switchRecoveryDataChoice → switchModalSheetModel`.
- **P1-2:** в `SyncSwitchPromptLayoutTest` добавлены поведенческие тесты наблюдаемого состояния обязательного окна (`DatasetSwitchPrompt` + `DataChoiceState` + `switchModalSheetModel`: 5-минутная загрузка с ростом `N из M`, ошибка → повтор, отмена, прогресс `plasma-sync`), а также усилена проверка проводки `SyncSwitchPrompt.kt` (запрет `progress = null` и любых вызовов `delay(...)`).
- **P2-1:** `PlasmaSyncController` теперь транслирует `route.downloads` в `downloadProgress`; поток подключён и в модальном окне (`SyncSwitchPrompt.kt`), и в настройках (`PlasmaSyncActions.downloadProgress` → `AppPlasmaSyncActions` → `PlasmaSyncPanel`).

### Прогоны после FIX

| Дата/время (+05) | Команда / мутация | Код выхода | Время | Результат |
| --- | --- | --- | --- | --- |
| 2026-12-15, 13:53 | `./gradlew :app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*'` | 0 | 10s | `BUILD SUCCESSFUL` (включая оба новых теста P1-1) |
| 2026-12-15, 13:55 | M4 · `SyncSwitchPrompt.kt` (`progress = sheet.progress` → `progress = null`) | 1 | ~15s | **Убита** (`SyncSwitchPromptLayoutTest`), откат `git checkout --` |
| 2026-12-15, 13:55 | M4b · `SyncSwitchPrompt.kt` (`switchModalSheetModel` возвращает `progress = null`) | 1 | ~15s | **Убита** (`SyncSwitchPromptLayoutTest`), откат `git checkout --` |
| 2026-12-15, 13:55 | M5 · `SyncSwitchPrompt.kt` (добавлен `delay(60L * 1_000)`) | 1 | ~15s | **Убита** (`SyncSwitchPromptLayoutTest`), откат `git checkout --` |
| 2026-12-15, 13:57 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 0 | 1m 6s | `BUILD SUCCESSFUL` (полный гейт; в предыдущем прогоне был несвязанный флейк `TorrServerSettingsViewModelTest`, повторный прогон зелёный) |

## FIX-2 (REV-SWITCH-PROMPT-PROGRESS-REUSE-2)

Дата: 2026-12-15. Закрыты замечания [REV-SWITCH-PROMPT-PROGRESS-REUSE-2.md](../reviews/REV-SWITCH-PROMPT-PROGRESS-REUSE-2.md) по решениям оркестратора:

1. **Выход без запирания при повторном `AUTHORIZATION`:** в `switchModalSheetModel` условие `showContinueOffline` расширено на `SyncError.AUTHORIZATION` (при доступной сети рядом с «Повторить» доступно «Продолжить без синхронизации», которое закрывает текущий вопрос с сохранением локальных данных).
2. **Сохранение причины при `TIMEOUT → Повторить → AUTHORIZATION` без второй копии состояния:** выбран вариант хранения последней ошибки восстановления в `DatasetSwitchPrompt` по ключу маршрута (`recoveryErrors: MutableMap<String, SyncError>` → `State.recoveryError`), очищаемой при новом `beginLoading` или при уходе маршрута из `SIGN_IN`. При замене `Waiting` (новый `QuestionId`) во время перехода `REFRESHING → SIGN_IN` ошибка `SyncError.AUTHORIZATION` сохраняется в `prompt.state.value.recoveryError` и выводится в форме входа `DatasetSignInRecovery` существующей локализованной строкой `cloudSyncErrorRes(SyncError.AUTHORIZATION, service)` (RU: «Нет доступа к Google Диску. Войдите в Google повторно.», EN: «No access to Google Drive. Sign in to Google again.») вместе с кнопкой «Продолжить без синхронизации».
3. **Утечка подписки на прогресс (P2):** в `DataChoiceState` добавлен `dispose()` (отменяет `progressJob` и `job`), вызываемый через `DisposableEffect(recovery)` в `DatasetSwitchModal`.
4. **Тесты и кадры:**
   - В `SwitchWatcherTest` усилен `repeat authorization error after new grant settles to FAILED without sticking in WORKING` (проверяет `showContinueOffline == true` и закрытие через `ContinueOffline` с сохранением локального набора) и добавлен постоянный тест `timeout then retry returning authorization keeps auth error and continue offline across waiting replacement`.
   - В `DebugSwitchScenario` добавлен сценарий `gd/auth-error` (`DebugSwitchScenarioTest` обновлён).
   - На `tv34` (`-s emulator-5632`) сняты кадры формы входа с ошибкой авторизации и «Продолжить без синхронизации» в RU и EN: [modal-ru-auth-error.png](switch-prompt-progress-reuse/modal-ru-auth-error.png), [modal-en-auth-error.png](switch-prompt-progress-reuse/modal-en-auth-error.png); `AndroidRuntime:E` пуст, эмулятор остановлен `adb -s emulator-5632 emu kill`, `adb devices -l` пуст.

### Прогоны после FIX-2

| Дата/время (+05) | Команда / стенд | Код выхода | Время | Результат |
| --- | --- | --- | --- | --- |
| 2026-12-15, 14:08 | `./gradlew :app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*' --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*'` | 0 | 11s | `BUILD SUCCESSFUL` (67 тестов) |
| 2026-12-15, 14:08 | Эмулятор `tv34` (`-s emulator-5632`, `gd/auth-error`, RU/EN) | 0 | 12s | Сняты `modal-ru-auth-error.png` и `modal-en-auth-error.png`; эмулятор остановлен, `adb devices -l` пуст |
| 2026-12-15, 14:10 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 0 | 1m 4s | `BUILD SUCCESSFUL` (полный гейт) |
