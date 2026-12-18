# REV-SWITCH-PROMPT-LOADING

Дата: 2026-12-15. Ветка: `switch-prompt-loading-state` (3 коммита от merge-base `287a4559`: `fe48b93b`, `bdcacb4d`, `331b7278`; 13 файлов).

## 1. Вердикт

**`fix`** — два блокера P1: повторный вход после 60-секундного таймаута в `DatasetSignInRecovery` срывается из-за `waitForNewGrant = false`, а ключевая логика 60-секундного таймаута и защиты `dispatch` в `WORKING` не покрыта тестами (3 мутации выжили).

## 2. Критерии приёмки

| Критерий | Статус | Где |
| --- | --- | --- |
| Загрузка видна при выборе/повторе; фокус не теряется и не перехватывается; «Назад» не закрывает | Выполнено | `DatasetSwitchPrompt.kt:169-170`, `SyncSwitchPrompt.kt:116-128,176-182`, `SwitchPromptLayout.kt:18-33` |
| Загрузка видна сразу после авторизации; фокус и «Назад» предсказуемы | Частично | `SyncSwitchPrompt.kt:89,206-232,262-265`, `SwitchWatcher.kt:69` (см. P1-1, P2-1, P2-2) |
| Ограничение 60 с: отмена корутин, понятная ошибка и повтор, нет гонки WORKING ↔ результат | Частично | `DatasetSwitchPrompt.kt:171-190` (выбор — ОК, но не покрыто тестами), `SyncSwitchPrompt.kt:220-232` (повтор после таймаута входа сломан — P1-1) |
| Окно не применяет выбор до окончания чтения Диска; синхронизация B2 не нарушена | Выполнено (но не покрыто тестом для `busy`) | `DatasetSwitchPrompt.kt:142` (`shown.busy`), `SwitchPromptLayout.kt:19`; мутация M6 выжила (P1-2) |
| UI против макета/токенов: нет `Color(0x…)` и `.dp` литералов вне `:ui:design`; самое длинное RU название влезает | Выполнено | `SyncSwitchPrompt.kt:116-128,206-219`, кадры `ru-loading.png`, `en-loading.png` + проверка `all/loading` на `tv34` |
| Мутации на ключевую логику (таймаут, переход в WORKING) валят тесты | Нет | `DatasetSwitchPromptTest.kt:66-96` — мутации M1, M2, M6 выжили (P1-2) |
| Гейт `:app-tv:testDebugUnitTest :app-tv:lintDebug` зелёный | Выполнено | Выход 0 (1m 45s) |

## 3. Находки

### P1-1 | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt:228-232`
- **Сценарий → результат:** После успешного входа в Google `provider.state.value.phase` переходит в `ProviderAuthPhase.AUTHORIZED`, `CloudAuthorizationPanel` вызывает `onAuthorized()` и переводит окно в `loadingAfterSignIn = true` (`SyncSwitchPrompt.kt:228-232`). Если пост-авторизационная загрузка длится 60 с (или `connectAutomatically()` снова возвращает `SyncError.AUTHORIZATION`), таймер (`SyncSwitchPrompt.kt:220-226`) сбрасывает `loadingAfterSignIn = false`, `signingIn = false`, выставляет `signInTimedOut = true` и просит «Войдите снова, чтобы повторить», но `controller.authState.value.phase` остаётся `AUTHORIZED`. При нажатии «Войти снова» (`SyncSwitchPrompt.kt:237-240`) запускается `controller.beginReauthentication()` на `Dispatchers.IO`, а на ближайшем кадре `CloudAuthorizationPanel(controller, service)` (`SyncSwitchPrompt.kt:228`) входит в композицию с `waitForNewGrant = false` по умолчанию. `shouldCompleteAuthorization(AUTHORIZED, cred, null, false)` (`CloudAuthorizationPanel.kt:93,124`) немедленно возвращает `true`, вызывает `onAuthorized()` → `setLoadingAfterSignIn(true)`, `CloudAuthorizationPanel` уходит из композиции, и его `DisposableEffect` (`CloudAuthorizationPanel.kt:127`) вызывает `controller.cancelSignIn()`, отменяя переавторизацию. Пользователь не получает QR-код и снова зависает на 60 секунд впустую. Та же проблема возникает и на первой попытке, если при `SyncError.AUTHORIZATION` `authState.phase` ещё `AUTHORIZED` (как уже учтено в `SyncSettings.kt:369`).
- **Свидетельство:** `SyncSwitchPrompt.kt:228`: `CloudAuthorizationPanel(controller, service) { ... }` без `waitForNewGrant = true`; `CloudAuthorizationPanel.kt:93,122-127`; `SyncSettings.kt:369`: `CloudAuthorizationPanel(cloud.controller, service, waitForNewGrant = cloud.needsSignIn)`.
- **Что исправить:** Передавать `waitForNewGrant = true` в `CloudAuthorizationPanel` внутри `DatasetSignInRecovery`, чтобы `onAuthorized` срабатывал только после получения нового `credentialId` от `beginReauthentication()`, и добавить тест/проверку повторного входа после таймаута.

### P1-2 | ПОДТВЕРЖДЕНО | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt:142,172-176`, `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt:66-96`
- **Сценарий → результат:** 60-секундный таймаут операции выбора (`withTimeout(APPLY_TIMEOUT_MS)` и `catch (e: TimeoutCancellationException)`) и запрет `dispatch` при `shown.busy` во время внешней загрузки не проверяются ни одним юнит-тестом. Тест `externalLongStepUsesWorkingStateAndReturnsToAuthorizationFailureOnTimeout` (`DatasetSwitchPromptTest.kt:85-96`), несмотря на название, таймаут не проверяет — он вручную вызывает `beginLoading` и `endLoading`.
- **Свидетельство:** Мутации M1 (удаление `withTimeout`), M2 (удаление `catch (TimeoutCancellationException)`) и M6 (удаление `|| shown.busy` в `dispatch`) — прогон `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*'` завершился с кодом выхода `0` для всех трёх мутаций (см. таблицу раздела 5).
- **Что исправить:** Добавить юнит-тесты с `kotlinx.coroutines.test.runTest` (виртуальное время): (1) зависший `apply` отменяется через 60 с, переводит состояние в `Phase.FAILED` с `SyncError.TIMEOUT` и `offline = true`, поздний результат не перетирает состояние, `retryShown()` успешно повторяет попытку; (2) `dispatch(Choose/Retry/ContinueOffline)` во время `beginLoading` (внешнего `WORKING`) игнорируется и не вызывает `apply`.

### P2-1 | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt:262-265`
- **Сценарий → результат:** В `DatasetSignInRecovery` эффект возврата фокуса `LaunchedEffect(signingIn) { withFrameNanos { }; focus.requestFocus() }` зависит только от `signingIn` и не имеет условия `if (!loadingAfterSignIn)`. Если окно было в `WORKING` при `signingIn == false` (например, после скрытия/повторного показа модалки пока активен `externalLoading`, или при таймауте сценария `gd/auth-loading`), то при переходе `loadingAfterSignIn` из `true` в `false` значение `signingIn` не меняется (`false -> false`), `LaunchedEffect` не перезапускается, и появившаяся кнопка «Войти снова» остаётся без фокуса на Android TV. Кроме того, при `loadingAfterSignIn == true` `focus.requestFocus()` вызывается для непривязанного `FocusRequester` (в отличие от `DatasetSwitchModal`, строка 176, где есть `if (cloud == null && !busy)` и `runCatching`).
- **Свидетельство:** `SyncSwitchPrompt.kt:262-265` против `SyncSwitchPrompt.kt:176-182`.
- **Что исправить:** Ограничить `LaunchedEffect` условием `if (!loadingAfterSignIn)`, добавить `loadingAfterSignIn` (или `question`) в ключи эффекта и обернуть `focus.requestFocus()` в `runCatching`.

### P2-2 | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt:69` (во взаимодействии с `SyncSwitchPrompt.kt:228-232`)
- **Сценарий → результат:** После успешной авторизации в `DatasetSignInRecovery` контроллер выполняет `connectAutomatically()` (`CloudSyncController.kt:137-138`) и при конфликте выставляет `SyncError.INITIAL_CHOICE_REQUIRED`. `SwitchWatcher` переходит в `Wait.CHOICE` и вызывает `episode(cloud)` (`SwitchWatcher.kt:68-84`), который первой строкой делает `drop(cloud.key)` (`SwitchWatcher.kt:69`) — ещё **до** сетевых запросов `acceptForeignGroupIfProven()` и `waitingQuestion()` (`SwitchWatcher.kt:70-75`). На время этих запросов `mutableWaiting` пуст → `DatasetSwitchPrompt.update()` сбрасывает `externalLoading` (`DatasetSwitchPrompt.kt:119`) и переводит диалог в `Phase.HIDDEN`. Окно загрузки исчезает посреди чтения Диска, открывая экран приложения под ним, а затем снова всплывает уже с вопросом выбора.
- **Свидетельство:** `SwitchWatcher.kt:68-83`, `DatasetSwitchPrompt.kt:119`.
- **Что исправить:** Не удалять ожидание из `mutableWaiting` до завершения `episode(cloud)` (или удерживать состояние загрузки в `SwitchWatcher`/`DatasetSwitchPrompt` на время `acceptForeignGroupIfProven()` и `waitingQuestion()`), чтобы переход от пост-авторизационной загрузки к вопросу «Какие данные оставить?» был непрерывным.

## 4. Прогоны

| Дата/время (+05) | Команда / стенд | Выход | Время | Ключевой вывод |
| --- | --- | --- | --- | --- |
| 2026-12-15, 04:36 | `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug` | 0 | 1m 45s | `BUILD SUCCESSFUL`; `lintDebug` и unit-тесты прошли |
| 2026-12-15, 04:37 | `./gradlew :app-tv:testDebugUnitTest --rerun-tasks --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*'` | 0 | 53s | `BUILD SUCCESSFUL`; все 44 теста прошли без кеша |
| 2026-12-15, 04:39 | `./gradlew :app-tv:assembleDebug` | 0 | 19s | `BUILD SUCCESSFUL` |
| 2026-12-15, 04:42 | Эмулятор `tv34` (API 34, порт 5632, `-no-window -no-snapshot`) | 0 | — | `gd/auth-loading` (RU) + `KEYCODE_BACK`: окно загрузки отображается, `BACK` не закрывает, в `logcat AndroidRuntime:E` ошибок нет. `all/loading` (RU) + `KEYCODE_DPAD_CENTER` + `KEYCODE_BACK`: переход `ASKING → WORKING`, кнопки скрыты, 4 провайдера и индикатор помещаются, `BACK` не закрывает. Эмулятор остановлен `adb -s emulator-5632 emu kill`, `adb devices -l` пуст. |
| 2026-12-15, 04:38 | `git diff main...HEAD -- '*.kt' \| grep -E '^\+.*(Color\(0x\|\.dp\b)'` | 0 | <1s | Литералов `Color(0x…)` и `.dp` в диффе нет |

## 5. Мутации

Все мутации проверялись командой `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*'` и откатывались через `git checkout -- <файл>`.

| # | Файл:строка | Мутация | Результат |
| --- | --- | --- | --- |
| M1 | `DatasetSwitchPrompt.kt:172` | Удалена обёртка `withTimeout(APPLY_TIMEOUT_MS)` | **ВЫЖИЛА** (выход 0) |
| M2 | `DatasetSwitchPrompt.kt:175-176` | Удалён `catch (e: TimeoutCancellationException)` | **ВЫЖИЛА** (выход 0) |
| M3 | `DatasetSwitchPrompt.kt:170` | Удалён `publish(working = question)` | Убита (`DatasetSwitchPromptTest.workingStateHidesChoiceActionsUntilTheLongStepCompletes`) |
| M4 | `DatasetSwitchPrompt.kt:207` | Удалена ветка `shown === external -> Phase.WORKING` | Убита (`DatasetSwitchPromptTest.externalLongStepUsesWorkingStateAndReturnsToAuthorizationFailureOnTimeout`) |
| M5 | `SwitchPromptLayout.kt:19` | Удалена ветка `state.busy -> emptyList()` | Убита (`DatasetSwitchPromptTest.workingStateHidesChoiceActionsUntilTheLongStepCompletes`, `SyncSwitchPromptLayoutTest.working hides actions and has no focus target`) |
| M6 | `DatasetSwitchPrompt.kt:142` | Удалена проверка `\|\| shown.busy` в `dispatch` | **ВЫЖИЛА** (выход 0) |

## 6. Визуальная проверка

Проверены глазами кадры автора (`docs/agents/reports/switch-prompt-loading/ru-loading.png`, `en-loading.png`) и собственные кадры на `tv34` (`gd/auth-loading` RU, `all/loading` RU до/после нажатия OK и после `BACK`):
- **Сетка и токены:** используется `PlasmaSize.Dialog` (440 dp), `PlasmaColors.Surface1` / `Surface3` / `Plasma` / `TextSecondary`, `PlasmaShape.Lg`, `PlasmaSpace.x2`/`x3`/`x6`, `PlasmaSize.FocusWidth`, `PlasmaScrim.DialogDim`. Новых литералов `.dp` и `Color(0x…)` нет. Индикатор статичный (без бесконечной анимации, соответствует `27-ui-performance.md`).
- **Фокус:** в `WORKING` (`gd/auth-loading` и `all/loading` после OK) фокус отсутствует на кнопках и не перехватывается спиннером; в `ASKING` (`all/loading`) ровно один фокус на «Взять данные из облака».
- **Длинные русские строки:** «Какие данные оставить?», «Google Диск · OneDrive · Яндекс Диск · Plasma Sync», «Взять данные из облака», «Оставить данные этого телевизора», «Загружаем данные из облака…», «Нужен вход в Google» и сноски помещаются без обрезки и наложений.
- **Мелкое наблюдение (без отдельной находки):** в `DatasetSwitchModal` подпись загрузки рендерится стилем `bodyMedium` (`SyncSwitchPrompt.kt:126`), а в `DatasetSignInRecovery` — `bodyLarge` (`SyncSwitchPrompt.kt:217`).

## 7. Честность отчёта автора

| Заявление в `SWITCH-PROMPT-LOADING.md` | Факт |
| --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` — выход 0 | Подтверждено для `:app-tv:testDebugUnitTest`, `:app-tv:lintDebug`, `:app-tv:assembleDebug` (выход 0). |
| «Операция выбора ограничена 60 секундами. Таймаут становится `TIMEOUT` и оставляет доступный повтор; пост-авторизационная загрузка также завершается таймаутом через 60 секунд, возвращая окно к входу.» | Код таймаута присутствует, но **не проверен ни тестами (M1, M2 выжили), ни эмулятором**; возврат к входу после таймаута сломан из-за `waitForNewGrant = false` (P1-1). |
| Кадры `ru-loading.png` / `en-loading.png` сняты на `tv34` через `gd/auth-loading`, реальный Google OAuth не проверялся | Честно указано в отчёте; кадры совпадают с собственным воспроизведением на `tv34`. |

## 8. Вопросы и вне объёма

- **Вне объёма:** `DatasetSwitchPrompt.kt:175` ловит `TimeoutCancellationException` напрямую вместо `withTimeoutOrNull`; при вызове из внешнего `withTimeout` это перехватило бы внешний таймаут, но в текущих вызывающих (`SyncSwitchPrompt.kt`) внешнего `withTimeout` нет.

## 9. Что не проверено

- Реальный OAuth-вход в Google / OneDrive / Яндекс Диск и чтение реального Google Drive (по правилам задачи реальные облака и аккаунты не трогались).
- Физические телевизоры (`<адрес ТВ>`, `<адрес ТВ>`) — не трогались; читаемость с дивана → A02, не проверено.
- 60-секундный таймаут вживую на эмуляторе (не ожидали 60 с реального времени).
