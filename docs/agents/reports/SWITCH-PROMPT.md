# SWITCH-PROMPT

> **Дата:** 2026-12-14, UTC
> **Ветка:** `contributor/switch-prompt-state-machine`
> **Основание:** [окно 8b](../../14-sync.md#свёртка-и-смена-набора), [решение владельца](../../11-decisions.md#2026-12-10-владелец-свёртка-и-смена-набора), [повторное ревью B2](../reviews/REV-SYNC-B2-2.md).

## Изменения

- `ebe86e66` вливает окно, контроллеры и подсказки из `q-syncui`. Разрешены четыре конфликта. Для файловых облаков оставлены правила групп, версий и миграции B2. Из ветки окна перенесены обработка ошибки первого чтения при миграции и запуск миграции соседей после успешного повтора.
- `f0213a14` вливает `rev-sync-b2-2` с отчётом и обычными JVM-тестами `ReviewB2RaceProbeTest` и `ReviewB2RelogProbeTest`. Тесты выполнялись, мутации M1 и M4 в этой ветке заново не вносились.
- `a84d9e49` вводит поколения вопросов. Обе кнопки выбора, повтор и выход офлайн передают группу, маршрут и поколение из показанного состояния. Автомат проверяет их под тем же мьютексом, который сериализует ответы. Ошибка хранит направление своей попытки. Известный маршрут может получить ответ при позднем появлении в другой группе. Новый вопрос того же маршрута в той же группе получает новое поколение. Контроллер связывает вопрос с конкретным подключением, а маршрут проверяет группу головы перед подтверждением.
- `52222e39` сохраняет локальный набор, привязку и отклонённое намерение при 409 Plasma Sync. При смене группы на сервере соседи приостанавливаются после подтверждения головы, перед локальной заменой. Восстановление открывает сохранённую ошибку без запроса commit. Явный повтор использует сохранённое намерение. Альтернативный выбор применяет данные сравниваемой группы сервера. Лист и карточка показывают «Обновите сервер Plasma Sync» и повтор.
- `2a332c30` удаляет `b2-switch-<head>` после подтверждения `b2-moved-<head>` в списке старой папки. ТВ с прежним указателем по-прежнему обнаруживает переход. Прерванная смена проверяется при изменении списка отметок или по истечении трёх минут на очередном обмене. В трафик-тесте после первой проверки прерванной смены следующий обмен снова делает один LIST.
- `586a6483` включает четыре JVM-теста выпуска позиции из событий плеера. Пауза, остановка, `ON_STOP` и окончание отправляют `flush=true` в путь сохранения. Периодическая запись сохраняет `flush=false`. Завершение отдельно передаёт признак окончания.
- `15d67764` удаляет также временную отметку, запись которой уже подтверждена через GET, а LIST ещё скрывает её. Удаление использует ID объекта, полученный при записи.

## Проверки

OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1, Coroutines 1.11.0, Android SDK API 37.0. Переменные `PLASMA_LIVE_*` исключены из прогонов. Время в таблице указано по Gradle.

| Старт | Команда | Код и длительность | Результат |
| --- | --- | --- | --- |
| 09:33:41 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 · 14 мин 9 с | Слияние `q-syncui`. 1 258 JVM-тестов, 6 пропусков, 0 падений и ошибок. APK собран. Lint 0 ошибок, 44 предупреждения и 1 замечание. |
| 09:48:05 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest' --tests '*CloudWaitingQuestionTest'` | 1 · 4 с | До исправления упали все 4 добавленные регрессии. Аналог выбора по ошибке чужой группы заменял локальное избранное, действие из очереди доходило до следующей группы, направление повтора менялось, ранее виденный поздний маршрут задавал вопрос. |
| 09:48:46 | `./gradlew :app-tv:testDebugUnitTest :core:sync:test` | 0 · 1 мин 6 с | Автомат, реальный контроллер с хранилищем в памяти, тесты приложения и ядра. Дополнительно проверены все устаревшие действия для нового поколения того же маршрута и отказ при сменившейся голове. |
| 09:50:30 | `./gradlew --continue :app-tv:testDebugUnitTest --tests '*DatasetMigrationTest' --tests '*PlasmaSyncFlowTest' :providers:sync:plasma-sync:test --tests '*theOldPlasmaContractRefusesTheNewGroupSwitchAndKeepsDataAndLink'` | 1 · 6 с | До исправления три падения. Сосед оставался `PENDING`, восстановление отправляло повторный commit, лист скрывал повтор. |
| 09:51:15 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetMigrationTest' --tests '*PlasmaSyncFlowTest' --tests '*PlasmaSyncSummaryTest' --tests '*PlasmaSyncControllerTest' :providers:sync:plasma-sync:test :core:sync:test` | 0 · 10 с | Сосед доступен при 409 и мигрирует после успеха. Link и избранное сохраняются. HTTP-фикстура считает commit и подтверждает альтернативное направление без повторной отправки отклонённого. |
| 09:51:41 | `./gradlew :providers:sync:google-drive:test --tests '*ProductB2TrafficTest'` | 1 · 2 с | Первая версия теста пыталась вызвать внутренний конструктор `Publication`. Фикстура переведена на обычные `RouteConnection.preview` и `confirm`. |
| 09:52:14 | `./gradlew :providers:sync:google-drive:test --tests '*ProductB2TrafficTest'` | 1 · 9 с | Два ожидаемых падения до исправления. Временная отметка оставалась в папке, обычный обмен делал два LIST. |
| 09:52:40 | `./gradlew :providers:sync:google-drive:test --tests '*ProductB2TrafficTest' --tests '*ReviewB2RelogProbeTest' :core:sync:test --tests '*ReviewB2RaceProbeTest'` | 0 · 10 с | Прошли 3 трафик-теста и 3 пробы ревью B2. |
| 09:53:23 | `./gradlew :app-tv:testDebugUnitTest --tests '*PlaybackPositionEventsTest'` | 0 · 4 с | Прошли 4 проверки событий плеера и флага `flush`. |
| 09:53:53 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 143 · 2 мин 21 с | Прервал собственный прогон во время тестов Google Drive, чтобы проверить случай скрытой в LIST отметки. |
| 09:56:35 | `./gradlew :providers:sync:google-drive:test --tests '*cleanup deletes a confirmed hint even before it appears in LIST'` | 1 · 2 с | Отметка оставалась после завершения перехода, если ещё отсутствовала в LIST. |
| 09:56:50 | `./gradlew :providers:sync:google-drive:test --tests '*ProductB2TrafficTest'` | 0 · 8 с | Прошли 4 теста трафика и смены указателя, включая удаление скрытой отметки по ID. |
| 09:57:04 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 · 12 мин 8 с | `BUILD SUCCESSFUL`, 217 задач, 25 выполнены, 192 актуальны. JUnit XML содержит 1 275 тестов, 6 пропусков, 0 падений и ошибок. APK собран. Lint 0 ошибок, 44 предупреждения и 1 замечание. |

В итоговом прогоне 734 Android JVM-теста, 53 теста ядра, 85 тестов Google Drive и 38 тестов Plasma Sync. Обе пробы повторного ревью B2 прошли. Продуктовый симулятор B2 прошёл 10 000 сценариев за 431,384 с. В модели B2 и модели B отдельно прошли по 10 000 сценариев. Трафик-тест для каждого облака подтвердил один LIST в простое на маршрут и прежние числа запросов для дельт и полных снимков.

## Границы проверки

Эмулятор `tv34` был занят. Визуальная приёмка, включая скриншот, допуск ±4 dp, D-pad и длинные подписи RU/EN, остаётся открытой. JVM покрывает список действий и назначение начального фокуса. Реальные облака, аккаунты и физические ТВ вне прогонов. Аппаратная приёмка → A02, не проверено.

Проверка плеера охватывает обработку событий и флаг записи. Работа Media3 и Room на устройстве остаётся проверить. Пробы гонки и нумерации B2 сохраняются в юнит-наборе. Продуктовый симулятор использует свои условия хранения и по-прежнему не моделирует гонку пишущей транзакции Room.

Читатели B2, собранные до этой правки, распознают только временную отметку `b2-switch-<head>`. Обнаружение завершённого перехода после её удаления требует сборки с поддержкой `b2-moved-<head>`.

## Файлы

- Автомат, наблюдатель и Compose-хост. [DatasetSwitchPrompt.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt), [SwitchWatcher.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt), [SyncSwitchPrompt.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt).
- Привязка вопроса и поведение при 409. [DatasetSwitchController.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchController.kt), [CloudSyncController.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt), [PlasmaSyncController.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt), [RouteConnection.kt](../../../core/sync/src/main/kotlin/app/plasmatv/core/sync/RouteConnection.kt), [SyncRuntime.kt](../../../core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt), [PlasmaSyncFlow.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncFlow.kt), [PlasmaSyncPanel.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncPanel.kt), [AppPlasmaSyncActions.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/AppPlasmaSyncActions.kt), [SyncSettings.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt), [RU](../../../app-tv/src/main/res/values/sync_strings.xml), [EN](../../../app-tv/src/main/res/values-en/sync_strings.xml).
- Смена указателя и трафик B2. [CloudFolderDestination.kt](../../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudFolderDestination.kt), [ProductB2TrafficTest.kt](../../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/sim/ProductB2TrafficTest.kt), [контракт](../../22-sync-contract.md#файловые-облака-b2).
- Регрессии окна и сервера. [DatasetSwitchPromptTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt), [CloudWaitingQuestionTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/CloudWaitingQuestionTest.kt), [DatasetMigrationTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetMigrationTest.kt), [PlasmaSyncFlowTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncFlowTest.kt), [PlasmaSyncSummaryTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/PlasmaSyncSummaryTest.kt), [PlasmaSyncDatasetTest.kt](../../../providers/sync/plasma-sync/src/test/kotlin/app/plasmatv/providers/sync/plasmasync/PlasmaSyncDatasetTest.kt).
- Выпуск позиции. [PlaybackController.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt), [PlaybackScreen.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt), [PlaybackPositionEvents.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackPositionEvents.kt), [PlaybackPositionEventsTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlaybackPositionEventsTest.kt).

## SWITCH-PROMPT-FIX, 2026-12-14

- Ветка ревью влита fast-forward до `7d30f747`. В `5d6f5ea0` свежий захват ожидания той же группы и маршрута после `STALE_CHOICE` сохраняет общий переход и получает новый идентификатор вопроса. При наличии подтверждённого ответа маршрут получает его автоматически. Если первая попытка устарела до подтверждения ответа, повторный вопрос перечисляет оба облака сразу. Самостоятельное новое ожидание после успешного ответа маршрута открывает новый вопрос. Обе пробы теперь выполняются в обычном наборе JVM. [Ревью](../reviews/REV-SWITCH-PROMPT.md), [автомат](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt), [пробы](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/ReviewSwitchPromptProbeTest.kt).
- В `a710e2f0` проверено направление «Повторить» после неудачной альтернативы в уже отвеченной группе. Обычный JVM-тест перезапуска проверяет отказ на первом commit, доступность соседа до commit, восстановление связи, совпадение группы и поколения после миграции и сохранение локального избранного. [Повтор](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt), [перезапуск](../../../core/sync/src/test/kotlin/app/plasmatv/core/sync/ReviewSwitchRestartProbeTest.kt).
- Мерж `36e3ab75` включает `main` на `e1e89c22` с A58, A59-P1/P3/P6, онбордингом и A60-1. В панели раздельные состояния загрузки списка устройств и отказа при смене набора. Список сохраняет резерв высоты из A59-P1, строка отказа предлагает повтор с подсказкой об обновлении сервера. Записи обеих веток сохранены в реестре решений. `DesignTokensCheckTest` прошёл без добавления токенов сверх изменений в `main`. Списки ключей `sync_strings.xml` совпадают, по 100 в RU и EN. [Панель](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncPanel.kt), [состояния панели](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncFlow.kt), [решения](../../11-decisions.md).

### Повторные проверки

Дата 2026-12-14, время UTC. OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1, Coroutines 1.11.0, Android SDK 37.0, AAR v0.1.8-plasma.1. Из гейта исключены переменные `PLASMA_LIVE_*`, `PLASMA_SYNC_TEST_BINARY` и ограничения сидов симуляции.

| Старт | Команда | Код и длительность | Результат |
| --- | --- | --- | --- |
| 13:48:14 | `./gradlew :app-tv:testDebugUnitTest --tests '*ReviewSwitchPromptProbeTest'` | 1 · 31,705 с | До исправления поздний OneDrive снова получил вопрос, а два облака одной группы получили два раздельных вопроса. |
| 13:49:08 | `./gradlew :app-tv:testDebugUnitTest --tests '*ReviewSwitchPromptProbeTest' --tests '*DatasetSwitchPromptTest' --tests '*CloudWaitingQuestionTest'` | 0 · 10,924 с | 36 тестов прошли, включая обе пробы и самостоятельное новое ожидание той же группы. |
| 13:49:52 | `./gradlew --continue :app-tv:testDebugUnitTest --tests '*retryKeepsTheFailedDirectionWithinAnAnsweredGroup' :core:sync:test --tests '*ReviewSwitchRestartProbeTest'` | 1 · 14,811 с | С M2 повтор выбрал облако вместо локальных данных. С M6 сосед преждевременно остался в `PENDING`. |
| 13:50:16 | `./gradlew :core:sync:test --tests '*ReviewSwitchRestartProbeTest'` с M7 | 1 · 11,924 с | Без переноса при восстановлении сосед остался в `PENDING`. |
| 13:50:33 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest' :core:sync:test --tests '*ReviewSwitchRestartProbeTest'` | 0 · 2,253 с | После отката мутаций прошли 26 тестов автомата и тест перезапуска. |
| 13:51:16 | `./gradlew :app-tv:testDebugUnitTest --tests '*DesignTokensCheckTest' --tests '*PlasmaSyncFlowTest' --tests '*ReviewSwitchPromptProbeTest' --tests '*SyncSwitchPromptLayoutTest'` | 0 · 42,999 с | 53 теста после слияния, включая 3 проверки токенов, 44 проверки потока Plasma Sync и 4 проверки состава действий и цели фокуса. |
| 13:52:06 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug --rerun-tasks` | 0 · 743,862 с | `BUILD SUCCESSFUL`, 219 задач выполнено. Из 1 573 JVM-тестов 6 пропущено, 0 падений и ошибок. Из них 995 тестов приложения, 54 ядра синхронизации и 85 Google Drive. APK собран. Lint: 0 ошибок, 46 предупреждений и 1 замечание. |
| 14:04:39 | `PLASMA_SYNC_SIM_CALIBRATE=1 ./gradlew :providers:sync:google-drive:test --tests '*.sim.LegacyReliabilityCalibrationTest' --rerun-tasks --info` | 1, ожидаемо · 171,387 с | Калибровка прежней схемы воспроизвела все ожидаемые дефекты на 10 000 сидах за 163,380 с внутри теста. |

Продуктовый B2 проверил сходимость каждого ТВ и обоих облаков на 10 000 сидах за 428,108 с внутри теста. Допустимые потери правок до первой отправки при переустановке — 52 147. Модели B и B2 прошли по 10 000 сидов за 67,790 и 80,976 с. Замер по каждому облаку подтвердил один LIST в простое на маршрут. На круг трёх ТВ стенд измерил 7 203 байта без правок, 9 031–15 105 байт для дельты и 1 260 947–1 264 999 байт для полного снимка. [Продуктовый симулятор](../../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/sim/ProductB2ReliabilityTest.kt), [замер трафика](../../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/sim/ProductB2TrafficTest.kt).

Калибровка вывела `findings={P0-3=6760, P0-2=665, final-oracle=779, enrollment=847, P0-1=13} missing=[]`. Код 1 исходит из проверки, которая намеренно падает при воспроизведении дефектов прежнего протокола. [Калибровка](../../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/sim/LegacyReliabilityCalibrationTest.kt).

Проверенный снимок `main` — `e1e89c22`. Во время проверок `main` продвинулся до `e6b2e5a4` с изменениями только в дорожной карте. Эти коммиты остаются за пределами проверенного слияния. [Дорожная карта](../../10-roadmap.md).

Эмулятор не запускался по заданию. Визуальная приёмка после слияния, кадры, D-pad и длинные подписи на экране остаются открытыми. Реальные облака, аккаунты и ТВ не использовались. Аппаратная приёмка → A02, не проверено.

## Эмулятор, 2026-12-14 (SYNC-EMU)

Эмулятор AVD `tv34`, порт 5632, `-no-window -no-snapshot`, 1920 × 1080, 320 dpi (1 dp = 2 px, допуск ±4 dp = 8 px). Сборка `app.plasmatv.tv.debug`. Реальные облака, аккаунты и телевизоры не использовались. Во время прогона эмулятор один раз упал сам (`Failed to find ColorBuffer`), поднят заново с теми же параметрами. Снимки: [switch-prompt/](switch-prompt/).

### Стенд (только `BuildConfig.DEBUG`)

Отдельные коммиты `eea83d74`, `97aa894d` и далее. Launch-extras читает только debug-сборка; в release флаги не задаются.

- `plasmatv.debug.switch_scenario` = `<маршруты>[/<сбой>]`: `gd`, `od`, `yd`, `plasma` через `+` или `all`; сбой `storage`, `offline`, `server-old`; `off` сбрасывает. Сценарий питает настоящий `DatasetSwitchPrompt`. Сохраняется в debug-настройках до ответа: убитый процесс находит вопрос снова.
- `plasmatv.debug.player` = `true|false`: хост окна считает плеер на экране. Это флаг, настоящий Media3-плеер не запускался.
- `plasmatv.debug.sync_fixture` = `gd:ok,od:choice,yd:offline,plasma:rejected`: состояния страницы «Синхронизация» подменяют потоки контроллеров; сопоставление потоков со строками, карточкой и листом Plasma Sync — боевой код. 409 моделируется состоянием маршрута, а не ответом настоящего сервера.

### Пункты

| № | Проверено | Результат | Снимки |
| --- | --- | --- | --- |
| 1 | Вопрос, ошибка с «Повторить», нет связи, старый сервер; RU и EN; четыре облака в одной группе | Окно 880 px = 440 dp, отступ 24 dp, радиус 20 dp, граница `surface3`, затемнение `bg` 70 % — как диалог 8.15 и `dialog-resume.html` (зазор между строками 16 px против 18 px в макете, в допуске). Фокус открывается на «Взять данные из облака», при ошибке уходит на «Повторить», три кнопки видны. «Продолжить без синхронизации» есть при сбое сети. Самое длинное: RU «Google Диск · OneDrive · Яндекс Диск · Plasma Sync», EN с «Продолжить без синхронизации» — 50…1030 px из 1080, умещается без прокрутки. | `ru-1…5`, `en-1…5` |
| 2 | «Назад» и D-pad; главная, каталог, настройки; плеер; онбординг | «Назад», стрелки влево/вверх/вниз окно не закрывают, фокус остаётся в окне. Окно появилось на главной, в каталоге и в настройках в момент прихода (`onNewIntent`). При флаге плеера окна нет, после снятия флага оно показано. Онбординг (все 5 шагов, `pm clear`) окна не показывал, после «Начать смотреть» окно появилось. | `en-6…15`, `ru-19`, `ru-20` |
| 3 | Убитый процесс при открытом окне | `force-stop`, запуск без extras → окно снова; после ответа и нового запуска окна нет. Постоянство самого маршрута (Room) по-прежнему проверяют JVM-тесты, на эмуляторе проверено только постоянство отладочного сценария. | `en-14`, `en-15` |
| 4 | Страница «Синхронизация», лист Plasma Sync | Четыре провайдера: Google Диск «5 мин назад», OneDrive «Выберите данные», Яндекс Диск «Ошибка», Plasma Sync «Повторить»; карточка сверху берёт самое срочное. Лист Plasma Sync после 409 показывает «Повторить» и «Обновите сервер Plasma Sync. Эта версия не принимает новый набор данных.». | `ru-21`, `ru-22` |

### Найдено и исправлено

1. **Названия облаков в EN-окне были русскими** («Google Диск · Яндекс Диск»): заголовок брался из строки `CloudService.title` при сборке контейнера. Красный тест: `DatasetSwitchPromptTest` (`routes`), `SyncSwitchPromptLayoutTest` (`switchTitleRes`) не компилировались. Окно получает ключи маршрутов и берёт названия из ресурсов. Коммит `c852f46b`; повторный снимок `en-2`, `en-6` показывает «Google Drive · OneDrive · Yandex Disk · Plasma Sync».
2. **Стенд: тот же сценарий после ответа не возвращал окно** (равные значения `StateFlow`). Красный тест `every launch of a scenario is a new injection`. Коммит `97aa894d`.
3. **Стенд: лист Plasma Sync открывался как «поиск сервера»**, потому что читает `actions.signedIn`, а не маршрут. Красный тест `the sheet of a linked plasma fixture opens connected`. Коммит после `97aa894d`.
4. **Лист Plasma Sync обрезал причину 409** («…не принимает новы…»): подпись строки ограничена двумя строками. Причина вынесена текстом под «Повторить». Красного теста нет: слой Compose на JVM не проверяется (нет Robolectric), отступление от правила. Коммит `25e77619`; повторный снимок `ru-22`.

### Не проверено

- Реальный плеер Media3 над окном: стенд использует флаг. Реальные облака и сервер Plasma Sync с настоящим 409: фикстура состояний, не обмен.
- Окно в состоянии «нет сети» до выбора (ASKING при отсутствии сети): на эмуляторе сеть Ethernet, режим полёта её не отключает. Покрыто `DatasetSwitchPromptTest`.
- Не сравнивалось с отрисованным HTML: `google-chrome` в PATH нет. Окна 8b в `docs/design/design/screens/` нет; сверка с разделом 8.15 ДС и числами `dialog-resume.html`. Для листа Plasma Sync при 409 макета нет (`settings-sync-server-error-update.html` описывает другой случай).
- Страница «Синхронизация» и лист — в EN не снимались (большая часть строк страницы закодирована по-русски). Экран каталога в EN тоже частично русский — вне задачи.
- В листе Plasma Sync при 409 нижняя строка «Выйти на этом ТВ» подрезана по краю панели; панель по ДС прокручивается, прокрутка D-pad не проверялась.
- Читаемость с дивана и аппаратная приёмка → A02, не проверено.

### Гейт

OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1, Android SDK 37.0. Дата 2026-12-14, UTC.

| Команда | Код и длительность | Результат |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 · 2 мин 8 с | `BUILD SUCCESSFUL`, 219 задач: 13 выполнены, 1 из кеша, 205 актуальны (задачи, не менявшиеся после предыдущих прогонов, не перезапускались). JUnit XML: 1 592 теста, 6 пропусков, 0 падений и ошибок (было 1 573; 19 добавлены в этой задаче). APK собран. Lint: 0 ошибок, 48 предупреждений (было 46), 1 замечание. Прирост предупреждений не разбирался. |

Каждый красный тест выполнялся отдельным запуском `:app-tv:testDebugUnitTest --tests …` до правки (ошибка компиляции на отсутствующих символах) и после неё (код 0). Эмулятор остановлен `adb -s emulator-5632 emu kill`.

