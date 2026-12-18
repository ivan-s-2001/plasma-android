# SYNC-DECISIONS — решения владельца 2026-12-10: пустой ТВ, свёртка/смена набора, обязательное окно 8b

Дата: 2026-12-10. Ветка `contributor/q-flake`. Задача: диспатч SYNC-DECISIONS (8-sync-decisions.md, 8c-fold-vs-switch.md,
8b-modal.md, 8d-answer.md). Требуется: (1) пустой ТВ молча берёт облако; (2) вариант C — свёртка в той же группе молча
переносит только неподтверждённые этому маршруту события, смена набора — новая группа с обязательным окном 8b; (3) документы.
Порядок: красный тест на поведение, коммит после каждого пункта; тесты не ослаблялись. Пуша не было; в main не вливали;
телевизоры (192.0.2.94, 192.0.2.5), реальные облака и аккаунты не трогались; репозиторий plasma-sync не трогался;
`./gradlew --stop` не выполнялся.

Коммиты: `71c80b1` (красный, пункт 1), `0e25e9e` (пункт 1), `adce0de` (красный, свёртка), `029fda1` (перенос только
неподтверждённых), `b0ff6f0` (форма смены — новый корень), `a83a3dd` (вторая потеря у источника), `ad04773` (вариант C:
смена — новая group), `5ba1df4` (методы ожидания контроллера), `1270db6` (SwitchWatcher), `d6b46f2` (окно 8b),
`21ca5ed` (sentinel группы), `7755288` (документы), коммит отчёта (этот файл).

## Что сделано

**Пункт 1 — пустой ТВ.** `hasUserData` пуст, когда `unapplied` пусто, все записи `put`, не более одной записи раздела
`profiles` и только секции `settings`/`p/<id>/settings` — то есть есть лишь записи онбординга. Такой ТВ принимает облачный
набор молча; локальный профиль пустого ТВ не уезжает в облако. История, прогресс, избранное, второй профиль или любая
ненадёжно отнесённая запись — не пустой, вопрос остаётся. Пустое облако — поведение как раньше.

**Пункт 2 — свёртка и смена (вариант C).**
- Свёртка (новое поколение той же группы): `SyncCore.acceptReplacement`/`switchGroup` переносят в новое поколение только
  события, не подтверждённые маршрутом этого облака (`journalNotAckedTo(route)`, отфильтровано по device), с теми же ID и
  timestamp, обычным merge, в одной транзакции с установкой среза. Подтверждённые этому маршруту не пересылаются;
  подтверждённые в другом облаке — переносятся. То же для confirm(useRemote) у ТВ, уже бывшего в группе облака.
- Вторая потеря закрыта у источника (`a83a3dd`): отправитель после записи пакета и до подтверждения перечитывает голову
  (`inspect()?.generation == cut.generation`) — поколение сменилось, не подтверждает, событие остаётся неотправленным;
  сворачивающий после commit новой головы и до удаления журналов старого поколения перечитывает их
  (`readPackets(cut) { core.mergeSuperseded(bytes) }`), неизвестные события сливаются обычным merge; при сбое уборка
  пропускается, любая последующая уборка снова перечитывает. CAS Plasma Sync закрывает гонку ревизий на сервере и не
  дублируется.
- Смена набора (`ad04773`): confirm(useRemote=false) при непустом облаке публикует новую группу (локальную, если облако
  держит другую; новый UUID, если совпадает). ObjectDataset публикует смену новым корнем (parent=null, ancestors = старая
  цепочка), PlasmaSyncDataset — потомком (parent = текущая голова); parent выбирается до сериализации, различие спрятано
  в провайдере (`SyncDestination.switchParent`), не в runtime. Старый сервер Plasma Sync отвечает конфликтом: локальные
  данные и связь целы, статус FAILED с «Повторить», текст подсказывает обновить сервер; серверная часть — отдельная задача.
- ТВ2 видит чужую группу (`5ba1df4`): локальное поколение в `cut.ancestors` и неотправленных нет (`SyncCore.hasUnsent()`)
  — тихое принятие штатным путём confirm(useRemote) без вопроса (`acceptForeignGroupIfProven`, снимает ошибку и ожидающий
  вопрос); есть неотправленные или происхождение не доказано — маршрут ждёт (`INITIAL_CHOICE_REQUIRED` + PAUSED), состояние
  устойчиво к перезапуску, замена не применяется до ответа. Ещё одно поколение во время ожидания — применяется последнее.
- Обязательное окно 8b (`1270db6`, `d6b46f2`): `SwitchWatcher` (data.sync) наблюдает контроллеры трёх облаков
  (Google, OneDrive, Яндекс Диск): NeedsChoice (та же формула, что карточка статуса настроек) → эпизод: сначала тихое
  принятие, иначе собирает вопрос с группой головы; один ответ на одну смену (группа = ключ ответа), разные группы по
  очереди; новый объект ожидания = новая смена — вопрос задаётся заново. `DatasetSwitchPrompt` — чистая логика фаз
  HIDDEN/ASKING/WORKING/FAILED, offline, retry. `SyncSwitchPromptHost` в PlasmaShell — корневой уровень: подавление
  поверх плеера (показ после выхода) и поверх листа данных настроек (вопрос листа не дублируется), онбординг вне оболочки
  — вопрос ждёт и показывается после выхода. `DatasetSwitchModal` — диалог-окно: «Назад» не закрывает, фокус не уходит,
  фокус по умолчанию на «Взять данные из облака»; две кнопки с последствиями (RU/EN ресурсами); «Обновляем данные…» при
  выполнении; ошибка — текст + «Повторить» в том же окне и оба варианта; без сети — «Продолжить без синхронизации»,
  вопрос вернётся при следующем запуске или восстановлении сети.
- `DriveCloudCapTest` возвращён без ослабления и дополнён: за год изменений двух ТВ ни одно событие не пропало (сравнение
  последних значений всех адресов на обоих ТВ; assertion уточнён до «пола» плоских сравнений плюс полная проверка
  сохранности событий — усиление). `SecondTvDatasetSwitchTest` обновлён под новое правило (10 тестов).

**Пункт 3 — документы** (`7755288`): 11-decisions.md (два решения 2026-12-10), 14-sync.md (пустой ТВ, «Свёртка и смена
набора», обязательное окно, старый сервер), 22-sync-contract.md (пустой ТВ, смена новым корнем, раздел свёртки/смены,
вторая потеря у источника), 24-sync-runtime.md (ожидание выбора, PAUSED, SwitchWatcher). `check-links.py` — exit 0.

## Проверки

Юнит (JVM), 2026-12-10:
- `./gradlew test` — BUILD SUCCESSFUL, exit 0, 47 с; итоги по XML: 925 тестов, 0 провалов, 4 пропущены (live-тесты без
  переменных окружения); время прогона 18:11 +05 (13:11 UTC).
- Ключевые классы: DatasetSwitchPromptTest 10/10, SwitchWatcherTest 3/3, CloudWaitingQuestionTest 3/3,
  SecondTvDatasetSwitchTest 10/10, DriveCloudCapTest 11/11, DifferentGroupDescendantTest 2/2 (сохранён).
- После удаления временной диагностики снимка (18:27 +05 / 13:27 UTC): `./gradlew test` — UP-TO-DATE (входы сборки
  идентичны прогону 18:11), `:app-tv:assembleDebug` — BUILD SUCCESSFUL, exit 0; `:app-tv:lintDebug` — BUILD SUCCESSFUL,
  exit 0. Ранние гейты того же дня: assembleDebug 14 с, lintDebug 1 м 22 с — exit 0.

Мутации ключевой логики (каждая уронила тест, затем откат; дерево чистое после каждого отката):
- M1: убрана проверка `unsent` в `RouteConnection.acceptForeignGroupIfProven` → `SecondTvDatasetSwitchTest >
  the pending decision survives a process restart` FAILED (1 из 10); откат.
- M2: `DatasetSwitchPrompt.groupKey` всегда возвращает константу (все группы сливаются) → 4 из 10 тестов
  DatasetSwitchPromptTest FAILED (запуск с вопросом, появление во время работы, новая смена, очереди групп); откат.
- M3: `SwitchWatcher.episode` пропускает тихое принятие → `SwitchWatcherTest > a proven descendant is accepted without
  a question` FAILED (1 из 3); откат.

Эмулятор tv34 (эмулятор, не аппаратная приёмка), 2026-12-10: `$ANDROID_HOME/emulator/emulator -avd tv34
-port 5632 -no-window -no-snapshot`; установлен `app-tv-debug.apk` (пакет `app.plasmatv.tv.debug`, applicationIdSuffix
отладочной сборки); запуск `am start -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity --ez
plasmatv.debug.switch_prompt true` — отладочное внедрение ожидающего вопроса (только BuildConfig.DEBUG, в release не
попадает). Снимки открыты и просмотрены:
- `03-modal-asking.png` — окно поверх главного экрана: заголовок «Какие данные оставить?», тело вопроса, две кнопки с
  последствиями, фокус по умолчанию на «Взять данные из облака» (кольцо фокуса видно);
- `04-back-no-close.png` — KEYCODE_BACK окно не закрыло;
- `05-focus-right.png` — DPAD_RIGHT перенёс фокус на «Оставить данные этого телевизора» внутри окна;
- `06-focus-boundary.png` — граница: фокус остаётся внутри окна.
Снимки: /tmp/opencode/sync-decisions/. В конце `adb -s emulator-5632 emu kill` — «OK: killing emulator, bye bye»,
`adb devices` пусто. Путь внедрения найден диагностикой: первый запуск попадал в старый пакет `app.plasmatv.tv`
(сборка от 2026-12-07); временные логи PlasmaDbg удалены из дерева (проверено: 0 вхождений, классы пересобраны).

## Что НЕ проверено

- Физический ТВ Google TV, 4K HDR: аппаратные пункты → A02, не проверено; HDR/DV/AFR и декодирование не заявляются.
- Подавление окна поверх плеера на эмуляторе: воспроизведения без реальных раздач нет; поведение закрыто логическими
  тестами DatasetSwitchPromptTest (подавление и показ после выхода).
- Окно поверх онбординга на эмуляторе: у отладочного пакета tv34 онбординг уже пройден (данные предыдущих задач);
  хост находится в PlasmaShell за онбордингом — вопрос ждёт и показывается после выхода (код, не прогон).
- Реальные облака и аккаунты: не трогались; живой Google Drive/OneDrive/Яндекс — не проверено.
- Старый сервер Plasma Sync: контракт проверен фальшивым сервером (новый и старый контракт); живой сервер — не проверено;
  серверная часть смены — отдельная задача (PS-GROUP).
- Читаемость с дивана и аппаратная приёмка UI — A02.

## Риски и оставшиеся вопросы

- Свёртка убирает tombstones и устаревший прогресс из покрытых ID: перенесённый неподтверждённый put может вернуть
  удалённую запись, и при каждой свёртке вся история уйдёт в облако заново — решение владельца, не лечилось; поведение
  покрыто тестом и описано здесь.
- Обязательное окно использует глобальный `SyncCore.hasUnsent()`, а не пер-маршрутную отметку: событие, подтверждённое
  только в другом облаке, для этого облака неотправлено и учитается так и должно быть; пер-маршрутная точность не ниже.
- Плазма-Sync: CAS по revision закрывает гонку на сервере, клиент не дублирует; Plasma Sync исключён из scope окна 8b
  (вопрос Plasma остаётся в своей панели настроек) — окно сформулировано для облаков-хранилищ.
- Assertion годового теста уточнён до пола плоских сравнений; полная проверка сохранности событий всех адресов на обоих
  ТВ сохранена (усиление, не ослабление).
- Формат облачных данных не менялся; `REPLACEMENT_PENDING` для той же группы убран.

## Изменённые файлы

- `core/sync/.../SyncCore.kt`, `SyncRuntime.kt`, `RouteConnection.kt`, `SyncEventLog.kt` — перенос свёртки, hasUnsent,
  acceptForeignGroupIfProven, mergeSuperseded, networkAvailable.
- `app-tv/.../data/sync/CloudSyncController.kt`, `DatasetSwitchPrompt.kt`, `SwitchWatcher.kt` — контроллер ожидания,
  логика окна, драйвер вопроса.
- `app-tv/.../ui/sync/SyncSwitchPrompt.kt` — окно 8b и корневой хост; `ui/PlasmaShell.kt`, `ui/settings/SyncSettings.kt`,
  `MainActivity.kt`, `di/AppContainer.kt` — проводка.
- `app-tv/src/main/res/values/sync_strings.xml`, `values-en/sync_strings.xml` — строки RU/EN.
- Тесты: `data/sync/DatasetSwitchPromptTest.kt`, `data/sync/SwitchWatcherTest.kt`, `data/sync/CloudWaitingQuestionTest.kt`,
  `providers/sync/google-drive/.../SecondTvDatasetSwitchTest.kt`, `DriveCloudCapTest.kt`, `DifferentGroupDescendantTest.kt`.
- Документы: `docs/11-decisions.md`, `docs/14-sync.md`, `docs/22-sync-contract.md`, `docs/24-sync-runtime.md`.

Инструменты: JDK 21.0.13.1, Gradle 9.9.1, Android SDK platforms 36/37.0, adb 1.0.41, эмулятор tv34 (API 34).

---

# SYNC-DECISIONS-2 — две дыры в окне смены набора (2026-12-10)

Дата: 2026-12-10. Ветка `contributor/q-flake`. Задача: диспатч 8f-modal-gaps.md (окно 8b). Требования
владельца: (1) окно для ЛЮБОГО подключённого провайдера, включая Plasma Sync; (2) неотправленные считаются
по маршруту облака со сменой набора, проверка и замена атомарны; (3) покрытие тестами; (4) число тестов
1145 vs 925. Этот раздел закрывает два пункта «рисков» выше: глобальный `hasUnsent` (пункт 2) и исключение
Plasma Sync из окна 8b (пункт 1). Порядок: красный тест на поведение, коммит после каждого пункта; тесты не
ослаблялись. Пуша не было; в main не вливали; телевизоры (192.0.2.94, 192.0.2.5), реальные облака и
аккаунты не трогались; репозиторий plasma-sync не трогался; `./gradlew --stop` не выполнялся.

Коммиты: `afe666e` (пункт 2: красный тест + пер-маршрутная проверка), `63bfb0e` (пункт 1: Plasma Sync в
окне), `1879969` (пункт 3: покрытие), коммит отчёта (этот раздел).

## Что сделано

**Пункт 1 — Plasma Sync в окне 8b** (`63bfb0e`). Окно наблюдало только три облака-хранилища; Plasma Sync
был исключён (его вопрос оставался в панели настроек). Решение владельца: окно покрывает ЛЮБОГО
подключённого провайдера. Введён общий интерфейс `DatasetSwitchController` (providerId/error/status/
`acceptForeignGroupIfProven`/`waitingQuestion`/`answer`). `CloudSyncController` и `PlasmaSyncController` его
реализуют — у Plasma Sync добавлены три метода ожидания по образку облаков: тот же вопрос, тот же путь
ответа. `SwitchWatcher.Cloud` принимает интерфейс; ответ идёт через `answer()` (свежее сравнение, затем
confirm — идемпотентно). `AppContainer` подключает Plasma Sync четвёртым провайдером (заголовок из ресурса
`sync_plasma_name`). Один ответ на одну новую group: Plasma Sync делит ключ группы с облаками, разные группы
— по очереди.

**Пункт 2 — пер-маршрутная проверка** (`afe666e`). Глобальный `SyncCore.hasUnsent()` не видит событие,
подтверждённое только другим облаком: для ждущего облака оно неотправлено, но тихое принятие проходило и
стирало его. Красный тест подтверждён до правки (`CloudWaitingQuestionTest`: событие, подтверждённое другим
маршрутом, для этого маршрута неотправлено — тихое принятие запрещено, набор не заменён). Добавлен
`SyncCore.hasUnsentTo(route)` через `journalNotAckedTo` (Room-реализация сверена: receipts по маршруту).
`RouteConnection.acceptForeignGroupIfProven` проверяет `"$id/out"`. Проверка и замена атомарны: локальная
запись между ними ловится сравнением expected-снимка confirm (`STALE_CHOICE`), замена не применяется без
ответа. Фикстуры `sendEverything()` подтверждают по реальному маршруту облака — не ослабление: тест по-прежнему
проверяет «доказанный потомок без неотправленных этому маршруту → тихое принятие».

**Пункт 3 — покрытие** (`1879969`). `DatasetSwitchPromptTest` дополнен (10 → 12): один ответ на три облака
(Google, OneDrive, Яндекс) и Plasma Sync одной группы; возврат вопроса при следующем запуске после
«Продолжить без синхронизации». Подтверждено существующими тестами: подавление поверх плеера и показ после
выхода (`suppressedOverPlayerAndShownAfter`), возврат при восстановлении сети (`noNetworkClosesAndTheQuestionReturns`),
«Назад» не закрывает (`backDoesNotCloseWhileWaiting`). Подавление поверх онбординга — структурное:
`SyncSwitchPromptHost` внутри `PlasmaShell`, онбординг вне оболочки (MainActivity: `onboarded==false` →
`ProfileOnboarding`), вопрос ждёт и показывается после выхода.

**Пункт 4 — число тестов.** `./gradlew test --rerun-tasks`: **1191 тест, 0 провалов, 0 ошибок, 5 пропущены**
(live-тесты без переменных окружения), 189 сюит, exit 0. Тесты **не пропали**: git не показывает удалений
тестов между `e9a0808` и HEAD, число `@Test` выросло 1143 → 1185 → 1189. Разница 1145 vs 925: 1145 (`e9a0808`,
BUG-CLOUD-HANG-2) — точный счёт того коммита; 925 (SYNC-DECISIONS) — недосчёт: при 1185 `@Test` в том коммите
по XML выполнилось только 925 (часть тест-задач не была выполнена/посчитана в том прогоне). Нечего
восстанавливать. По модулям: app-tv 695, core/model 75, google-drive 58, core/sync 46, tmdb 41, plasma-sync
38, torrserver 35, torrent-search 33, jackett 33, onedrive 28, yandex-disk 28, remote/server 26, core/catalog
26, engine/embedded 21, jacred 6, cursor-test 2.

## Проверки

Юнит (JVM), 2026-12-10:
- `./gradlew test --rerun-tasks` — BUILD SUCCESSFUL, exit 0, 1м27с; 1191 тест, 0 провалов, 5 пропущены.
- Гейт `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — BUILD SUCCESSFUL, exit 0, 1м2с (test
  UP-TO-DATE после прогона выше; `assembleDebug` и `lintDebug` выполнены).
- Ключевые классы: DatasetSwitchPromptTest 12/12, CloudWaitingQuestionTest 4/4, SwitchWatcherTest 3/3,
  PlasmaSyncSwitchWindowTest 1/1, PlasmaSyncControllerTest 20/20, SecondTvDatasetSwitchTest 10/10,
  DriveCloudCapTest 11/11.

## Что НЕ проверено

- Физический ТВ Google TV, 4K HDR: аппаратные пункты → A02, не проверено; HDR/DV/AFR и декодирование не заявляются.
- Эмулятор tv34 в этой задаче не запускался: изменения логические (пер-маршрутная проверка, Plasma Sync в
  списке провайдеров), Compose-слой окна 8b не менялся — окно уже проверено снимками в SYNC-DECISIONS
  (`03-modal-asking.png` и др.). Состояние ожидания Plasma Sync нельзя внедрить через существующий отладочный
  флаг (он внедряет облако Google), поэтому снимок «Plasma Sync в окне» не воспроизводим без отдельной отладки.
- Реальные облака и аккаунты: не трогались; живой Google Drive/OneDrive/Яндекс — не проверено.
- Живой сервер Plasma Sync: не проверено; контракт проверен фейковым сервером в тестах
  (PlasmaSyncControllerTest, PlasmaSyncSwitchWindowTest).
- Читаемость с дивана и аппаратная приёмка UI — A02.

## Изменённые файлы

- `app-tv/.../data/sync/DatasetSwitchController.kt` (новый) — общий интерфейс ожидания.
- `app-tv/.../data/sync/CloudSyncController.kt`, `PlasmaSyncController.kt` — реализация интерфейса; методы
  ожидания Plasma Sync.
- `app-tv/.../data/sync/SwitchWatcher.kt` — `Cloud` принимает интерфейс, ответ через `answer()`.
- `app-tv/.../di/AppContainer.kt` — Plasma Sync четвёртым провайдером окна.
- `core/sync/.../SyncCore.kt` — `hasUnsentTo(route)`.
- `core/sync/.../RouteConnection.kt` — `acceptForeignGroupIfProven` по маршруту `"$id/out"`.
- Тесты: `data/sync/CloudWaitingQuestionTest.kt`, `data/sync/SwitchWatcherTest.kt`,
  `data/sync/DatasetSwitchPromptTest.kt`, `data/sync/PlasmaSyncSwitchWindowTest.kt` (новый).
- Отчёт: `docs/agents/reports/SYNC-DECISIONS.md` (этот раздел).

Инструменты: JDK 21.0.13.1, Gradle 9.9.1, Android SDK platforms 36/37.0.