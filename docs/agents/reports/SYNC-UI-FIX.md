# SYNC-UI-FIX — отчёт

**Задача:** исправить замечания REV-SYNC P1-2 (а, б, в) и P1-4 (а, б, в) в UI синхронизации
(обязательное окно смены набора 8b, подавление окном листа, отказ старого сервера Plasma Sync).
**Ветка:** `contributor/q-syncui`. **Дата:** 2026-12-14. **Базовый коммит:** 8bf17e96.

## Что сделано

Шесть пунктов; на каждый — красный тест первым, затем фикс, отдельный коммит. Тесты не ослаблялись.

- **P1-2а** — `CloudSyncController.confirm`: `work.launch { … }` + `join()` **не перебрасывали** исключения
  корутины (проверено диагностикой), поэтому сбой ответа «проглатывался» и окно 8b закрывалось, как будто
  ответ прошёл. Заменено на `work.async<Unit>` + `await()`: `SyncFailure`/прочие исключения пробрасываются,
  `mutableError` выставляется, окно остаётся в FAILED с «Повторить». Побочно: `DataChoiceState.choose` больше
  не зовёт `linked()` при сбое. — красный `ca33f7e3`, фикс `16dfc5ba`.
- **P1-2б** — `DatasetSwitchPrompt`: ответ группы запоминается (`groupAnswers: groupKey → useCloud`); облако,
  которое только что стало ждать для **уже отвеченной** группы, получает данный ответ автоматически
  (`autoAnswerLateParticipants`, только для ключей, которых `seen` ещё не видел). Известный ключ с новым
  объектом — новое изменение набора и по-прежнему переспрашивает (`aNewSetChangeAsksAgain` сохранён).
  — красный `a0986f8d`, фикс `8061333b`.
- **P1-2в** — новый чистый класс `DataChoiceSheetSuppression` (`report`/`dispose`) в `app.plasmatv.tv.data.sync`;
  свойство AppContainer `dataChoiceSheetSuppression` (internal). В `SyncSettings` обвязка:
  `LaunchedEffect(report)` + `DisposableEffect(container) { onDispose { dispose() } }` — подавление
  заканчивается **вместе с уничтожением листа**, а не «зависает» после его закрытия; хост читает `.open`.
  — `b0335c5c`.
- **P1-4а** — `SyncRuntime.migrateRoute`: обновление PENDING перенесено в начало функции, первый
  `destination.inspect()` — внутрь `try`. Сбой первого inspect теперь даёт **FAILED** (повтор доступен),
  а не вечный PENDING (holdOthers уже выставил PENDING до вызова). — красный `602a49ba`, фикс `256f3be9`.
- **P1-4б** — `PlasmaSyncController`: добавлен `scope` первым параметром (зеркалит `CloudSyncController`),
  свойства `owner`/`work`/`migration`; `syncNow()` теперь при FAILED-миграции повторяет перевод через
  `retryMigration()` (под `lock`, в `work`), затем будит воркер — раньше звал только `resumeRoute`, который
  блокирует любой маршрут в карте миграций, и перевод оставался FAILED навсегда. Обновлены AppContainer
  и фикстуры тестов. — красный `92c91a2d`, фикс `e7f0bfb3`.
- **P1-4в** — отказ старого Plasma Sync сервера (409 → `SyncError.GENERATION_CONFLICT` на маршруте
  `plasma-sync`) помечается `DatasetSwitchPrompt.State.serverOld` (только для ключа `plasma-sync`);
  `DatasetSwitchModal` при `serverOld` показывает неиспользованную строку `sync_switch_server_old`
  («Сервер Plasma Sync нужно обновить — он не принимает новый набор данных.») вместо generic-ошибки;
  «Повторить» повторяет перенос (снова конфликт, пока сервер не обновлён). Конфликт **другого** маршрута —
  generic-ошибка. — красный `676ef1ac`, фикс `2a867307`.

Вспомогательно (`7d93d2b7`, только `BuildConfig.DEBUG`): debug-инъекция сбоя ответа
`plasmatv.debug.switch_prompt_fail` — внедрённый ответ 8b падает, чтобы окно осталось в FAILED
(скриншот окна ошибки) вместо скрытия. Расширяет существующую инъекцию `plasmatv.debug.switch_prompt`.

## Что проверено и чем

**Юнит** (красный → зелёный на каждый пункт):

| Пункт | Тест(ы) |
| --- | --- |
| P1-2а | `CloudWaitingQuestionTest.a failed answer keeps the window open with retry` |
| P1-2б | `DatasetSwitchPromptTest.aLateCloudOfAnAnsweredGroupGetsTheGivenAnswer`, `…aNewSetChangeStillAsksAgainAfterGroupAnswer` |
| P1-2в | `DataChoiceSheetSuppressionTest.disposingEndsSuppressionEvenWithTheSheetOpen`, `…disposingTwiceStaysClosed` (+ `anOpenDataSheetSuppressesTheModal`, `aClosedSheetDoesNotSuppress`) |
| P1-4а | `DatasetMigrationTest.an inspect failure during migration lands FAILED not pending` |
| P1-4б | `DatasetMigrationTest.sync now retries a failed plasma migration` |
| P1-4в | `DatasetSwitchPromptTest.aRejectedPlasmaSyncSwitchMarksServerOld`, `…aGenerationConflictOfAnotherRouteIsNotServerOld` |

Полный прогон `:app-tv:testDebugUnitTest`: **706 тестов, 0 падений, 0 ошибок**.

**Гейты:** `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — **BUILD SUCCESSFUL, код выхода 0**,
2026-12-14 (тестовый прогон ~01:22, финальное подтверждение на HEAD 01:29:03–01:29:04). Live-сервисы,
реальные облака и TVs не задействовались.

**Эмулятор tv34** (`emulator-5632`, порт 5632, `-no-window -no-snapshot`; экземпляр уже был запущен,
второй не поднимался; в конце `adb -s emulator-5632 emu kill`):

- Окно 8b в фазе **ASKING** отображается поверх домашнего экрана (debug-инъекция); фокус — на кнопках
  ответа (по умолчанию «Взять данные из облака», `RequestFocusOnShow`).
- После ответа (инъекция сбоя) окно остаётся в **FAILED**: текст ошибки «Не удалось применить выбор.
  Повторите или выберите другой вариант.» виден, окно **не закрывается** — ядро P1-2а подтверждено. На
  скриншоте фокус на кнопке «Взять данные из облака»; кнопка «Повторить» не отрисована (нулевая ширина,
  см. «Что НЕ проверено»). Скриншот: [SYNC-UI-FIX-tv34-switch-error-window.png](SYNC-UI-FIX-tv34-switch-error-window.png).
- Длинные русские строки окна (заголовок, тело, ярлыки кнопок, сноски-последствия) отображаются без
  переполнения и обрезки.

## Что НЕ проверено

- **Фокус на «Повторить» на эмуляторе — не подтверждён.** В фазе FAILED кнопка «Повторить» получает
  нулевую ширину (`bounds=[0,0][0,0]` в uiautomator): три кнопки в `Row` не помещаются в окно шириной
  440 dp (`PlasmaSize.Dialog`), строка переполняется. Это **существующая** проблема исходной реализации 8b
  (коммит `d6b46f24`), не внесённая SYNC-UI-FIX; макета окна 8b в `docs/design/design/screens/` нет,
  сверять раскладку не с чем. Логика повтора (`DatasetSwitchPrompt.retry()`) покрыта юнит-тестами.
  Требует отдельной правки макета (раскладка трёх кнопок либо вынос «Повторить» отдельной строкой).
- **Подсказка «обновите сервер» (P1-4в) на эмуляторе** — debug-инъекция внедряет `STORAGE`, а не
  `GENERATION_CONFLICT` на `plasma-sync`; выбор строки `sync_switch_server_old` и флаг `serverOld`
  проверены юнит-тестами, на живом окне 8b не показывались.
- **Строка имён нескольких облаков** (самое длинное русское название провайдера в `state.titles`) —
  debug-инъекция внедряет одно облако, строка имён показывается только при `titles.size > 1`; на эмуляторе
  не проверялась. Прочие длинные русские строки окна — выше, отображаются корректно.
- **Compose-обвязка P1-2в** (`LaunchedEffect`/`DisposableEffect` в `SyncSettings`) — не юнит-тестируется
  на JVM: в test-зависимостях `:app-tv` нет Robolectric/Compose runtime. Отклонение от правила «красный
  тест первым» зафиксировано; обвязка (подавление листом и его снятие после уничтожения) проверена
  на эмуляторе косвенно — окно 8b показывается поверх экрана и не подавляется без листа.
- **Аппаратные пункты** (Google TV, 4K HDR, HDR/DV/AFR, декодирование, читаемость с дивана) → A02, не проверено.
  Эмулятор и сборка не подтверждают аппаратную приёмку.

## Версии инструментов/зависимостей

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21. Эмулятор tv34 (Android TV, образ из AVD `tv34`).
Engine AAR v0.1.8-plasma.1 — из кеша проекта.

## Риски и оставшиеся вопросы

- Переполнение «Повторить» в окне 440 dp (существующая проблема макета 8b): кнопка повторения в
  FAILED-состоянии невидима и недостижима. Не входит в шесть пунктов задачи; нужна отдельная правка
  макета с согласованием раскладки (макета 8b отсутствует).
- Логика повтора, авто-ответа поздним участникам и подавления окна корректны на уровне чистого кода
  (юнит-тесты); остаточный риск — только Compose-раскладка трёх кнопок.
- Cloud-хранилище (свёртка, журнал) не трогало (решение владельца 2026-12-13 — переписывается отдельно).

## Изменённые файлы

Основной код:
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt` — P1-2а
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt` — P1-2б, P1-4в
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DataChoiceSheetSuppression.kt` — P1-2в (новый)
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt` — P1-4б
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt` — P1-2в, P1-4б, debug-инъекция
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt` — P1-2в (обвязка)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt` — P1-4в, debug-инъекция
- `app-tv/src/main/kotlin/app/plasmatv/tv/MainActivity.kt` — debug-инъекция
- `core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt` — P1-4а

Тесты:
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/CloudWaitingQuestionTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DataChoiceSheetSuppressionTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetMigrationTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncControllerTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncSwitchWindowTest.kt`

Документация: этот отчёт и скриншот `docs/agents/reports/SYNC-UI-FIX-tv34-switch-error-window.png`.

---

# SYNC-UI-FIX — правки REV-SYNC-UI-FIX (второй круг)

**Задача:** исправить шесть находок P1 ревью [REV-SYNC-UI-FIX](../reviews/REV-SYNC-UI-FIX.md) (2026-12-14).
**Ветка:** `contributor/q-syncui`. **Дата:** 2026-12-14. **База круга:** `1dfe048b`.

## Что сделано

Шесть пунктов; на каждый — красный тест первым, затем фикс, отдельный коммит. Тесты не ослаблялись.

- **P1-1** — «Повторить» видима и достижима в FAILED. Три действия в одном `Row` не помещались в окно
  440 dp (на tv34 «Повторить» получал `bounds=[0,0][0,0]`). Новый чистый класс `SwitchPromptLayout`
  (`switchActions(state)`, `switchFocusTarget(state)`); `DatasetSwitchModal` складывает действия
  столбиком (по одному на строку, на всю ширину — по DS 8 для диалогов, без новых компонентов) и
  переводит фокус на «Повторить», когда появляется ошибка. — `455dddbb`.
- **P1-2б** — ошибка, исходный выбор и «Повторить» привязаны к группе упавшего ожидания
  (`failedGroup`): поздний автоответ группы G, упавший пока окно спрашивает про H, больше не
  маршрутизирует повтор на H. Обычный и автоматический ответ сериализованы `answerMutex` — второй
  ждёт первого, а не входит в `apply` параллельно (проба ревью: attempts-before-completion=3). — `083c2427`.
- **P1-2в** — участник той же группы, появившийся **во время** ответа, получает ответ группы:
  сериализация `answerMutex` не даёт `update` исполняться во время ответа, OneDrive не помечается
  увиденным до установки `groupAnswers[G]` и затем авто-отвечается. Регрессионный тест (красный без
  мьютекса, зелёный с ним; проба ревью phase=ASKING, lateAnswers=[] воспроизведена). — `e9620739`.
- **P1-4** — после 409 старого Plasma Sync успешный повтор доводит перенос соседнего маршрута в
  текущем процессе. `RouteConnection.previewLocked` после успешного `finish(link)` зовёт
  `runtime.republishOthers` — раньше продолжение фоновых миграций осталось в ветви `confirmLocked`,
  и сосед застревал в PENDING до перезапуска. — `2629565f`.
- **P1-5** — понятная причина 409 в листе Plasma Sync и при фоновом отказе. Интерактивно:
  `PlasmaSyncFlow.problem` больше не превращает `GENERATION_CONFLICT` в `OTHER` — панель называет
  обновление (`sync_plasma_update` + подсказка, RU/EN), повтор через «Включить синхронизацию»;
  онбордингу не нужен корневой хост. Фоновый отказ: `rememberPlasmaSyncStatus` читает состояние
  миграции, лист и онбординг говорят словами карточек облаков («Обновляем данные…» / «Не удалось
  обновить» + подсказка повтора); повтор — «Синхронизировать сейчас» (retryMigration, закрыт в P1-4б). — `cca2b615`.
- **P1-6** — отмена пробрасывается без фиксации успешного ответа. `submitAnswer` при отмене `apply`
  пересчитывает окно (было phase=WORKING, busy=false — пересчёт после `finally` пропущен); автоответ
  при отмене убирает ключ из `seen`, чтобы перезапущенный эффект авто-ответил участника снова, а не
  задавал вопрос об уже отвеченной группе; `CloudSyncController.confirm` больше не глотает отмену
  `await()` — отменённый вызывающий не засчитывает ответ успешным, перенос в собственном scope
  контроллера продолжается. — `674eed49`.

## Что проверено и чем

**Юнит** (красный → зелёный на каждый пункт; `:app-tv:testDebugUnitTest`):

| Пункт | Тест(ы) |
| --- | --- |
| P1-1 | `SyncSwitchPromptLayoutTest` (4 теста: столбик действий RU/EN-ярлыки, фокус на повторе в FAILED) |
| P1-2б | `DatasetSwitchPromptTest.aLateAutoAnswerFailureIsBoundToItsOwnGroup`, `…aSecondAnswerDoesNotEnterWhileTheFirstRuns` |
| P1-2в | `DatasetSwitchPromptTest.aParticipantAppearingDuringTheAnswerGetsTheGroupAnswer` (красный без мьютекса — проверено откатом) |
| P1-4 | `DatasetMigrationTest.a successful retry after the old server conflict completes the neighbor migration` (тайм-аут 20 с без правки) |
| P1-5 | `PlasmaSyncFlowTest.the old server conflict at the choice asks for an update` (красный без маппинга — проверено откатом), `PlasmaSyncSummaryTest` (3 теста) |
| P1-6 | `DatasetSwitchPromptTest.aCancelledAnswerIsNotRecordedAsSuccessful`, `…aCancelledAutoAnswerIsRetriedAtTheNextUpdate`, `CloudWaitingQuestionTest.a cancelled answer is not counted as successful` (ворота commit в фикстуре) |

Полный прогон `:app-tv:testDebugUnitTest`: **721 тестов, 0 падений, 0 ошибок** (706 прежних + 15 новых).

**Гейт:** `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — **BUILD SUCCESSFUL, код выхода 0**,
2026-12-14 04:22:58–04:24:12 UTC (1м13с), 215 задач (22 выполнены, 193 из кеша). APK собран; lint —
44 предупреждения (столько же, сколько на гейте ревью — новых нет). Live-сервисы, реальные облака и TVs
(192.0.2.94, 192.0.2.5) не задействовались; push/merge не выполнялись.

## Что НЕ проверено

- **Снимок tv34 после правок — не проверено, tv34 занят.** `adb devices` не пуст: `emulator-5632`
  (AVD tv34, порт 5632, `-no-window -no-snapshot`) запущен другим процессом (08:57, qemu PID 488750,
  CPU ~86 %); экземпляр не трогался и не перезапускался. Раскладка столбика и смена фокуса на
  «Повторить» подтверждены только чистым кодом (`SyncSwitchPromptLayoutTest`); Compose-рендеринг
  на устройстве — нет. В `:app-tv` нет Robolectric/Compose test runtime, раскладка диалома
  юнит-тестом не проверяется.
- **D-pad-достижимость кнопок столбика** на эмуляторе — не подтверждена (фокус переводится явно через
  `switchFocusTarget`; остальная навигация стрелками — Compose-слой).
- **RU/EN-отображение новых строк на устройстве** — ресурсы `sync_plasma_update(_hint)`,
  `sync_migration_failed(_hint)`, `sync_migrating` присутствуют в values/ и values-en/; на экране
  не показывались.
- **Аппаратные пункты** (Google TV, 4K HDR, HDR/DV/AFR, декодирование, читаемость с дивана) → A02, не проверено.

## Версии инструментов/зависимостей

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Coroutines 1.11.0, Android SDK API 37.0.
Engine AAR v0.1.8-plasma.1 — из кеша проекта.

## Риски и оставшиеся вопросы

- Остаточный риск — только Compose-раскладка (столбик действий, фокус): проверена логика, рендеринг
  требует снимка tv34, когда эмулятор освободится.
- `republishOthers` в `previewLocked` и `acceptForeignGroupIfProven` теоретически могут вызвать
  двойной перенос (намеренный перевод + тихое принятие при pending-намерении) — состояние практически
  недостижимо, `migrateRoute` идемпотентен (уже перенесённый маршрут только очищает отметку).
- Cloud-хранилище (свёртка, журнал) не трогало (решение владельца 2026-12-13 — переписывается отдельно).

## Изменённые файлы (второй круг)

Основной код:
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt` — P1-1 (столбик, фокус на повторе)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SwitchPromptLayout.kt` — P1-1 (новый, чистая логика)
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt` — P1-2б, P1-2в, P1-6
- `core/sync/src/main/kotlin/app/plasmatv/core/sync/RouteConnection.kt` — P1-4
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncFlow.kt` — P1-5
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/AppPlasmaSyncActions.kt` — P1-5 (migration в статусе)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt` — P1-5 (plasmaSummary)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt` — P1-5 (подсказка карты)
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt` — P1-6 (отмена await)

Тесты:
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPromptLayoutTest.kt` (новый)
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetMigrationTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncFlowTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/PlasmaSyncSummaryTest.kt` (новый)
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/CloudWaitingQuestionTest.kt`

Документация: этот отчёт (раздел правок).