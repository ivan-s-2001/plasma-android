# REV-SWITCH-PROMPT-LOADING-2

Дата: 2026-12-15. Ветка: `switch-prompt-loading-state` (локальная ветка ревью `review-switch-prompt-loading`), проверялся только коммит `91b3304c` (`Fix switch prompt review findings`, 9 файлов, `+172/-11`).

## 1. Вердикт

**`merge`** — все замечания `REV-SWITCH-PROMPT-LOADING.md` (P1-1, P1-2, P2-1, P2-2) закрыты, мутации M1/M2/M6 убиты, гейт `:app-tv:testDebugUnitTest :app-tv:lintDebug` зелёный; новых P0/P1 не выявлено (зафиксирован один неблокирующий P2).

## 2. Критерии приёмки (по коммиту `91b3304c`)

| Критерий | Статус | Где |
| --- | --- | --- |
| P1-1: повторный вход после 60-с таймаута требует новый grant | Выполнено | `SyncSwitchPrompt.kt:228` (`waitForNewGrant = true`), `CloudSignInSharedPanelTest.kt:93-97` |
| P1-2: мутации M1/M2/M6 убиваются юнит-тестами | Выполнено | `DatasetSwitchPromptTest.kt:29-85` (M1, M2, M6 подтверждены повторно — все 3 убиты) |
| P2-1: фокус возвращается после внешнего busy и не дёргает непривязанный requester | Выполнено | `SwitchPromptLayout.kt:15-22`, `SyncSwitchPrompt.kt:262-267`, `SyncSwitchPromptLayoutTest.kt:34-49`, кадр `review-focus-tv34.png` |
| P2-2: окно загрузки не пропадает между авторизацией и появлением вопроса о группе | Выполнено | `SwitchWatcher.kt:36,53-57,64,74-92`, `SwitchWatcherTest.kt:252-272` (мутация M7 убита) |
| Нет новых гонок, утечек корутин, литералов `Color(0x…)`/`.dp` | Выполнено (с оговоркой P2-1 ниже) | `SwitchWatcher.kt:53-92`, `SyncSwitchPrompt.kt:228,262-267` |
| Гейт `:app-tv:testDebugUnitTest :app-tv:lintDebug` зелёный | Выполнено | Выход 0 (1m 25s) + адресный прогон `--rerun-tasks` (выход 0, 41s) |

## 3. Находки

Новых блокеров P0/P1 нет.

### P2-1 (новый, не блокирует) | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt:53-57`
- **Сценарий → результат:** После успешного повторного входа в `DatasetSignInRecovery` метод `connectAutomatically()` может связать облако молча (та же группа: `mutableEnabled = true`, `mutableError = null`). Если сразу после этого, до завершения первого цикла фоновой синхронизации (до перехода `status.phase` в `ProviderPhase.IDLE`), пропадает сеть или синхронизация уходит в ретрай, `status?.phase` становится `WAITING_NETWORK` или `WAITING_RETRY` (`!= ProviderPhase.IDLE`). При `error == null`, `authState.phase == AUTHORIZED` и прежнем `signIn(cloud)` в `mutableWaiting` условие `SwitchWatcher.kt:53-57` остаётся в `Wait.REFRESHING` и не вызывает `drop(cloud.key)`. Модалка остаётся на «Загружаем данные из облака…» на 60 с, после чего срабатывает UI-таймаут (`SyncSwitchPrompt.kt:220-226`) с возвратом на «Войти снова», хотя аккаунт уже авторизован и связан.
- **Свидетельство:** `SwitchWatcher.kt:53-57`: `status?.phase != ProviderPhase.IDLE` держит `Wait.REFRESHING` при `WAITING_NETWORK` и `WAITING_RETRY` (`SyncScheduler.kt:15`).
- **Что исправить (не блокирует слияние):** Сузить условие `Wait.REFRESHING` до фаз реального переподключения/старта (или снимать `signIn`-ожидание, когда маршрут уже включён и не ждёт выбора группы / не находится в `PAUSED(AUTHORIZATION)`).

## 4. Прогоны

| Дата/время (+05) | Команда | Выход | Время | Ключевой вывод |
| --- | --- | --- | --- | --- |
| 2026-12-15, 04:59 | `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug` | 0 | 1m 25s | `BUILD SUCCESSFUL`; `lintDebug` и unit-тесты прошли |
| 2026-12-15, 05:00 | `./gradlew :app-tv:testDebugUnitTest --rerun-tasks --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*SwitchWatcherTest*' --tests '*CloudSignInSharedPanelTest*'` | 0 | 41s | `BUILD SUCCESSFUL`; все адресные тесты выполнены без кеша |
| 2026-12-15, 05:02 | `git show 91b3304c -- '*.kt' \| grep -E '^\+.*(Color\(0x\|\.dp\b)'` | 0 | <1s | Литералов `Color(0x…)` и `.dp` в коммите нет |

## 5. Мутации

Все мутации вносились по одной, проверялись адресным запуском `:app-tv:testDebugUnitTest` и немедленно откатывались через `git checkout -- <файл>` (после прогонов `git status --short` пуст).

| # | Файл:строка | Мутация | Результат |
| --- | --- | --- | --- |
| M1 | `DatasetSwitchPrompt.kt:172` | Удалена обёртка `withTimeout(APPLY_TIMEOUT_MS)` | **Убита** (`EXIT=1`, 4s): `DatasetSwitchPromptTest.applyTimeoutCancelsWorkShowsTimeoutAndRetryCanSucceed` |
| M2 | `DatasetSwitchPrompt.kt:175-176` | Удалён `catch (e: TimeoutCancellationException)` | **Убита** (`EXIT=1`, 6s): `DatasetSwitchPromptTest.applyTimeoutCancelsWorkShowsTimeoutAndRetryCanSucceed` |
| M6 | `DatasetSwitchPrompt.kt:142` | Удалена проверка `\|\| shown.busy` в `dispatch` | **Убита** (`EXIT=1`, 4s): `DatasetSwitchPromptTest.chooseRetryAndOfflineDispatchAreIgnoredDuringExternalWork` |
| M7 | `SwitchWatcher.kt:53-57` | Удалена ветка `Wait.REFRESHING` | **Убита** (`EXIT=1`, 8s): `SwitchWatcherTest.relogin keeps the mandatory window visible while watcher refreshes the group` |

## 6. Визуальная проверка

Проверен глазами кадр автора `docs/agents/reports/switch-prompt-loading/review-focus-tv34.png` (`tv34`, `gd/auth-loading`, EN):
- Заголовок «Sign in to Google again», статичный индикатор загрузки и подпись «Loading data from cloud…» центрированы, без обрезки и наложений; кнопки «Sign in again» и «Disconnect this cloud» скрыты, фокуса нет.

## 7. Честность отчёта автора

| Заявление в `SWITCH-PROMPT-LOADING.md` (раздел «Дополнение») | Факт |
| --- | --- |
| M1, M2, M6 убиты соответствующими тестами в `DatasetSwitchPromptTest` | Подтверждено повторным прогоном (все 3 упали с `EXIT=1`). |
| `SwitchWatcherTest.relogin keeps the mandatory window visible while watcher refreshes the group` проходит и ловит пропадание окна | Подтверждено (тест зелёный без кеша, M7 его валит). |
| Кадр `review-focus-tv34.png` показывает busy-состояние без кнопок входа/отключения | Подтверждено визуально. |

## 8. Вопросы и вне объёма

- Нет.

## 9. Что не проверено

- Эмулятор не запускался повторно (по условиям повторного ревью достаточно кадра автора `review-focus-tv34.png`).
- Реальный OAuth и облака, а также физические телевизоры (`<адрес ТВ>`, `<адрес ТВ>`) не трогались; читаемость с дивана → A02, не проверено.
