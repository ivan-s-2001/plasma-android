# REV-SWITCH-PROMPT-PROGRESS-REUSE-3

Дата — 2026-12-15. Проверен только `6afe1b00` ветки `switch-prompt-progress-reuse`. Рабочая ветка ревью — `rev-switch-prompt-progress-2`, исходный `HEAD` — `6afe1b00`. Объём задан [REV-2](REV-SWITCH-PROMPT-PROGRESS-REUSE-2.md), разделом [FIX-2](../reports/SWITCH-PROMPT-PROGRESS-REUSE.md#fix-2-rev-switch-prompt-progress-reuse-2) и решением оркестратора о выходе из обязательного окна после неудачной авторизации. Базовый сценарий описан в [8b](../../14-sync.md#свёртка-и-смена-набора).

## Вердикт

**`merge`**. Обе пробы P1 из REV-2 прошли, включая продолжение без синхронизации с сохранением локального набора. Гейт прошёл с фактическим исполнением тестов. Поздняя ошибка завершённого вопроса может отобразиться в следующем вопросе того же маршрута (P2).

## Критерии приёмки

| Критерий | Результат | Свидетельство |
| --- | --- | --- |
| Повторный `AUTHORIZATION` на доступной сети | Выполнено | `SwitchWatcherTest.kt:318–350` с `networkAvailable = true` получил `FAILED`, ошибку `AUTHORIZATION`, фокус «Повторить» и `showContinueOffline = true`. Вызов `ContinueOffline` перевёл окно в `HIDDEN`, группа осталась `fixture-local`. Кнопки связывают модель с действиями в `SyncSwitchPrompt.kt:241–268` и `DatasetChoiceSheet.kt:141–169`. |
| `TIMEOUT → Повторить → AUTHORIZATION` | Выполнено | `SwitchWatcherTest.kt:357–399` получил новый `QuestionId`, `FAILED`, `needsSignIn` и `recoveryError == AUTHORIZATION`. Новый `DataChoiceState` даёт `null` для листа сравнения. Форма читает ошибку, отображает «Войти снова» и разрешает `ContinueOffline` в `SyncSwitchPrompt.kt:198–227,286–327`. Действие скрыло окно и сохранило `fixture-local`. Повтор с управляемым порядком доставки ответа также прошёл. |
| Очистка ошибки при успехе, отключении и смене группы, изоляция вопросов | Частично | Проба очистки прошла для `beginLoading → endLoading` без ошибки, перехода к вопросу другой группы, исчезновения маршрута и показа вопроса другого облака. Поздний `endLoading` после удаления маршрута может снова записать ошибку, см. P2. `DatasetSwitchPrompt.kt:87–101,117–127,230`. |
| `dispose()` освобождает старое состояние и сохраняет прогресс живого листа | Выполнено для проверенного перехода | Два `DataChoiceState` с одним потоком увидели `1/3`. После `dispose()` старого только живое состояние получило `2/3`. `DisposableEffect` привязан к экземпляру `recovery` по ключам `question, cloud` до разветвления на форму и лист. `DataChoiceState.kt:49–56,85–90`, `SyncSwitchPrompt.kt:190–198`. |

## Находки

**P2 · ПОДТВЕРЖДЕНО на уровне `DatasetSwitchPrompt` · `DatasetSwitchPrompt.kt:95–101,125–127,230`.** Ошибка может перейти в новый вопрос **того же** маршрута. В пробе показан Google `SIGN_IN`, вызван `beginLoading(oldId)`, маршрут удалён через `update(emptyList(), false, true)`. Затем доставлен запоздалый `endLoading(oldId, TIMEOUT)` и создан свежий Google `SIGN_IN`. Новый `QuestionId` получил старую ошибку (`expected null, but was:<TIMEOUT>`). В приложении `update` и завершение сравнения приходят из разных корутин. `retainAll` удаляет записи в момент ухода маршрута, а следующий `endLoading` пишет ошибку по ключу маршрута без проверки текущего ожидания. При новом `SIGN_IN` форма может преждевременно показать старую ошибку и «Продолжить без синхронизации». Выход из окна сохраняется. Критерий исправления — сохранять ошибку при замене ожидающего `Waiting` внутри одного восстановления и отвергать завершение после удаления маршрута.

## Прогоны

JVM, OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, Coroutines 1.11.0. Дата всех строк — 2026-12-15.

| Начало | Команда | Код выхода · время | Результат |
| --- | --- | --- | --- |
| 14:11:58 | `./gradlew :app-tv:testDebugUnitTest :core:sync:test` | 0 · 33,083 с | `BUILD SUCCESSFUL`. Обе тестовые задачи `FROM-CACHE`. |
| 14:13:04 | `./gradlew :app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*' --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*'` | 0 · 2,426 с | `BUILD SUCCESSFUL`, тестовая задача `FROM-CACHE`. |
| 14:13:40 | `./gradlew :app-tv:testDebugUnitTest --rerun :core:sync:test --rerun --no-build-cache` | 0 · 63,571 с | `BUILD SUCCESSFUL`, запущены обе тестовые задачи. XML содержит 1246 тестов приложения и 54 теста ядра без падений. |
| 14:15:00 | `./gradlew :app-tv:testDebugUnitTest --tests '*SwitchWatcherTest*' --tests '*Rev3RecoveryProbeTest*' --no-build-cache` | 1 · 15,918 с | 17 тестов, один упал на поздней ошибке (P2). Обе пробы REV-2, очистка в обычном порядке и прогресс живого листа прошли. |
| 14:17:20 | `./gradlew :app-tv:testDebugUnitTest --rerun --tests '*SwitchWatcherTest*' --tests '*DatasetSwitchPromptTest*' --tests '*SyncSwitchPromptLayoutTest*' --tests '*DebugSwitchScenarioTest*' --no-build-cache` | 0 · 13,761 с | `BUILD SUCCESSFUL` после отката. В XML 67 тестов, без падений и пропусков. |

В дополнительной пробе `reviewReplacementDisposesRecoveryBeforeAuthResultReturnsToUi` реальный контроллер с фикстурой хранилища вернул `TIMEOUT`, затем `AUTHORIZATION`. `StandardTestDispatcher` удерживал возобновление UI-корутины, пока watcher не заменил вопрос. Вызван `dispose()` старого состояния до возобновления. Новый вопрос получил `AUTHORIZATION` и закрылся через `ContinueOffline`.

## Мутации

Команда для каждой строки — `./gradlew :app-tv:testDebugUnitTest --tests '<фильтр>' --no-build-cache`. Мутации вносились по одной. Временные пробы и изменения исходников удалены перед коммитом отчёта.

| Начало | Мутация | Фильтр | Код выхода · время | Результат |
| --- | --- | --- | --- | --- |
| 14:15:47 | Убрать `AUTHORIZATION` из условия показа выхода без синхронизации. | `*SwitchWatcherTest.repeat authorization error*` | 1 · 12,672 с | Убита. Упал тест повторного `AUTHORIZATION`. |
| 14:15:59 | Сохранять ошибку только при совпадении `externalLoading` со старым `QuestionId`. | `*SwitchWatcherTest.reviewReplacementDisposesRecoveryBeforeAuthResultReturnsToUi` | 1 · 10,685 с | Убита. Проба замены вопроса завершилась по таймауту. |
| 14:16:10 | Убрать отмену `progressJob` из `dispose()`. | `*Rev3RecoveryProbeTest.reviewDisposingPreviousRecoveryKeepsLiveCollector` | 1 · 3,861 с | Убита. Старый сборщик получил `2/3`, ожидалось `1/3`. |

## Кадры и сверка с FIX-2

- [RU](../reports/switch-prompt-progress-reuse/modal-ru-auth-error.png) и [EN](../reports/switch-prompt-progress-reuse/modal-en-auth-error.png), оба `1920 × 1080` по `identify`. В обоих видны локализованные заголовок и сообщение об ошибке, вход, отключение облака и выход без синхронизации. Строки помещаются, включая русское «Продолжить без синхронизации». Начальный фокус в модалке выделяет «Войти снова» в обоих кадрах.
- Сопоставлены [кадр выбора](../reports/switch-prompt-progress-reuse/modal-ru-choice.png), [кадр прогресса](../reports/switch-prompt-progress-reuse/modal-ru-progress.png) и [раздел 8.15](../../design/18-design-system.md#815-диалоги-и-панели). Форма входа визуально отличается от высокого листа сравнения, сохраняя центральное размещение, затемнение и белый активный фокус. Код использует ширину 440 dp, радиус 20 dp и затемнение 70 % из токенов. Приращение FIX-2 использует имеющиеся `GhostButton`, ресурсы текста и `PlasmaColors.Danger`.
- Кадры подтверждают внешний вид ветки `gd/auth-error`, а переходы watcher, закрытие окна и сохранение набора проверены отдельно JVM-пробами. Подтверждена остановка старого сборщика прогресса. Очистка ошибки, описанная в FIX-2, имеет исключение для позднего завершения.

## Границы

Эмулятор повторно не запускался по заданию. D-pad, переходы в живой композиции, фактический допуск в dp и журналы прогона автора отдельно не проверялись. Проверены сохранённые кадры и указанный JVM-гейт. Физические ТВ → A02, не проверено. Реальные облака и аккаунты не использовались. За рамками ревью — общий гейт автора и замечания REV-2, которых `6afe1b00` не касался.

## Открытые вопросы

Нет.
