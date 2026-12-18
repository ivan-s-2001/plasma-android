# SWITCH-PROMPT-LOADING

Дата: 2026-12-15. Ветка `switch-prompt-loading-state`, база — копия от `main`.

## Что сделано

- Модель обязательного окна переводится в `WORKING` на время ответа и повторной попытки. Во время работы выбор скрыт, фокуса на кнопках выбора нет; после завершения снова показывается следующий вопрос или окно закрывается, после ошибки показывается `FAILED` с повтором.
- Добавлено внешнее состояние долгой работы для периода после успешной авторизации. Повторное чтение группы/данных облака показывает статичный индикатор и строку «Загружаем данные из облака…» / “Loading data from cloud…”. Во время этой фазы Back не закрывает окно, кнопки отключения и входа не фокусируются.
- Операция выбора ограничена 60 секундами. Таймаут становится `TIMEOUT` и оставляет доступный повтор; пост-авторизационная загрузка также завершается таймаутом через 60 секунд, возвращая окно к входу.
- Debug-only сценарии `gd/loading` и `gd/auth-loading` держат состояние работы; `plasmatv.debug.language=ru-RU|en-US` задаёт язык кадров без смены языка профиля.

## Проверки

| Дата/время (+06) | Команда / стенд | Результат |
| --- | --- | --- |
| 2026-12-15, 05:32 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | Выход 0, `BUILD SUCCESSFUL` (4,9 с; конфигурация и задачи преимущественно из кеша). |
| 2026-12-15, около 03:30 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*'` | Выход 0; проверки фаз WORKING, отсутствия действий и фокуса, внешнего долгого шага, debug-сценария. |
| 2026-12-15, около 05:25 | `./gradlew :app-tv:assembleDebug :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*DebugSwitchScenarioTest*'` | Выход 0 после финальной правки fixture и кнопок. |
| 2026-12-15, около 05:20 | Эмулятор `tv34`, API 34, порт 5632, emulator 37.2.13.0 | `gd/auth-loading`: RU и EN показали текст загрузки в обязательном окне; кнопки входа/отключения скрыты. Снимки: [RU](switch-prompt-loading/ru-loading.png), [EN](switch-prompt-loading/en-loading.png). Эмулятор остановлен командой `adb -s emulator-5632 emu kill`; после остановки `adb devices -l` не показал устройств. |

Первый red-прогон добавленного теста layout завершился ожидаемым падением: в `WORKING` отображались действия выбора и цель фокуса. После исправления этот тест проходит.

## Не проверено и ограничения

- Успешный вход в реальный Google и чтение реального Google Drive не выполнялись. `gd/auth-loading` напрямую включает пост-авторизационную фазу модели; `gd/loading` имитирует задержку операции выбора. Реальные облака, аккаунты и телевизоры не использовались.
- Эмуляторный кадр подтверждает рендер состояния и локализацию, но не является проверкой настоящей OAuth-авторизации.
- Пуша, слияния в `main` и `./gradlew --stop` не было.

## Коммиты

- `fe48b93b` — `Show loading in dataset switch prompt`.
- `bdcacb4d` — `Model long switch prompt work and timeout`.
- Текущий коммит содержит финальную debug fixture для кадров, отчёт и снимки.

## Файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DebugSwitchScenario.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SwitchPromptLayout.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/MainActivity.kt`
- `app-tv/src/main/res/values/sync_strings.xml`, `app-tv/src/main/res/values-en/sync_strings.xml`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudSignInSharedPanelTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DebugSwitchScenarioTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPromptLayoutTest.kt`
- `docs/agents/reports/SWITCH-PROMPT-LOADING.md`, `docs/agents/reports/switch-prompt-loading/ru-loading.png`, `docs/agents/reports/switch-prompt-loading/en-loading.png`, `docs/agents/reports/switch-prompt-loading/review-focus-tv34.png`

## Дополнение: закрытие REV-SWITCH-PROMPT-LOADING (2026-12-15)

Закрыты P1-1, P1-2, P2-1 и P2-2 из [ревью Gemini Neon](REV-SWITCH-PROMPT-LOADING.md).

- **P1-1 — повторный вход.** `DatasetSignInRecovery` передаёт `waitForNewGrant = true` в `CloudAuthorizationPanel`. Проверка callsite добавлена в `CloudSignInSharedPanelTest`; до исправления она краснела. Старый `AUTHORIZED` credential теперь не завершает новую попытку и не отменяет панель через `DisposableEffect`.
- **P1-2 — таймаут и блокировка действий.** Виртуальный тест `applyTimeoutCancelsWorkShowsTimeoutAndRetryCanSucceed` продвигает тестовые часы на 60 секунд и проверяет отмену исходной операции, `FAILED/TIMEOUT`, `offline`, а затем успешный повтор. `chooseRetryAndOfflineDispatchAreIgnoredDuringExternalWork` проверяет Choose, Retry и ContinueOffline при внешнем WORKING.
- **P2-1 — фокус.** `recoveryFocusTarget` не выбирает кнопку в busy и возвращает фокус на видимую кнопку после busy. Compose-эффект теперь зависит от `signingIn` и `loadingAfterSignIn`, запрашивает фокус только при наличии цели и обрабатывает `FocusRequester` через `runCatching`. Логика и wiring покрыты `SyncSwitchPromptLayoutTest`.
- **P2-2 — непрерывность окна.** `SwitchWatcher` сохраняет ожидание во время post-login refresh: промежуточное `AUTHORIZED + error=null` помечается `REFRESHING`, а `episode` заменяет ожидание только после сравнения. При silent accept или отсутствии вопроса ожидание удаляется. Интеграционный `relogin keeps the mandatory window visible while watcher refreshes the group` сначала падал с фазами `[FAILED, WORKING, HIDDEN]`, после исправления проходит.

### Проверка мутациями

Мутации вносились по одной в рабочий файл; соответствующий адресный тест завершался кодом 1. После каждого прогона мутация немедленно отменялась; все три исходные защиты сохранены.

| Мутация | Адресный тест | Результат при мутации |
| --- | --- | --- |
| M1: убрать `withTimeout(APPLY_TIMEOUT_MS)` | `DatasetSwitchPromptTest.applyTimeoutCancelsWorkShowsTimeoutAndRetryCanSucceed` | Убита: coroutine осталась активна после виртуальных 60 секунд. |
| M2: убрать `catch (TimeoutCancellationException)` | Тот же timeout-тест | Убита: состояние не перешло в `FAILED/TIMEOUT`. |
| M6: убрать `shown.busy` из dispatch guard | `DatasetSwitchPromptTest.chooseRetryAndOfflineDispatchAreIgnoredDuringExternalWork` | Убита: Choose вызвал `apply` во время внешнего WORKING. |
| P2-1: вернуть `LaunchedEffect(signingIn)` | `SyncSwitchPromptLayoutTest.recovery focus effect tracks busy transition and guards detached requester` | Убита: проверка ключа перехода busy провалилась. |

### Дополнительная проверка

| Дата/время (+06) | Команда / стенд | Результат |
| --- | --- | --- |
| 2026-12-15, около 05:45 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*SwitchWatcherTest*' --tests '*CloudSignInSharedPanelTest*'` | Выход 0 после восстановления мутаций; адресные тесты прошли. |
| 2026-12-15, около 05:50 | `./gradlew :app-tv:assembleDebug` | Выход 0, `BUILD SUCCESSFUL`. |
| 2026-12-15, 05:52 | tv34, API 34, порт 5632; debug `gd/auth-loading` на EN | Кадр после правки фокуса: [review-focus-tv34.png](switch-prompt-loading/review-focus-tv34.png). Accessibility dump содержал “Loading data from cloud…”; “Sign in again” и “Disconnect this cloud” отсутствуют в busy-состоянии. Back в этом прогоне не проверялся. Эмулятор остановлен `adb -s emulator-5632 emu kill`; `adb devices -l` пуст. |
| 2026-12-15, 05:56–05:58 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | Выход 0, `BUILD SUCCESSFUL` за 1m 18s. |

Реальный OAuth и облака не использовались; таймаут проверялся виртуальным временем, а не ожиданием 60 секунд на устройстве.
