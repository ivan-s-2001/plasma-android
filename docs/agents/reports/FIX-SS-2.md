# FIX-SS-2 — запуск синхронизации и рост журнала

Дата проверок 2026-12-06. База `3819b2b`, ветка `contributor/fix-sync-state-startup`. Room v9, ранее опубликованный JSON схемы, миграции 7→8 и 8→9 и облачный протокол v1 сохранены.

| Шаг | Реализация и приёмка |
| --- | --- |
| 1. Старт | Нечитаемые блоки сохраняются в той же таблице под отрицательными индексами. Сброс журнала и локальных привязок, импорт материализованных записей и установка новой группы выполняются атомарно. Области приложения и runtime сообщают об ошибках, отмена распространяется. После `oversize` холодный старт завершился, PID сохранился через 8 с. `verifyRecovery` подтвердил наличие карантина и просмотренной записи в Room и в восстановленном наборе. |
| 2. Черновик | Декодирование позиции выполняется до применения черновика. При ошибке содержимое в лог не выводится. После `poison` и холодного старта `verifyPoison` записала 12 345 мс и проверила очистку повреждённого черновика. |
| 3. Журнал | JVM-тест исполняет SQL production-класса на SQLite JDBC. Проверяет раздельные маршруты, разреженный ACK, сброс таблиц и повторную доставку после forgetRoute. Эмуляторная фаза `forget` проверяет те же операции на Android SQLite. |
| 4. Позиция | Пакет удерживает изменяемую позицию до пяти минут без изменений. Пауза, остановка, фон и конец направляют запись через значимую ревизию. Снимок забирает актуальное значение. `growth` моделирует 240 тиков по 15 с с двумя обменами на тик, затем закрывает сеанс и проверяет немедленную выдачу позиции. В журнале до закрытия одно событие, строк подтверждений ноль. |
| 5. Снимок и ACK | До построения набора ID Room проверяет число строк и бюджет JSON. Для кучи ТВ введён локальный предел 500 000 ID. Реплика обрабатывает ID порциями по 500 вне транзакции активации связи. Опубликованное намерение допускает повтор после сбоя. ACK удаляет квитанции под головой. На 350 400 ID первый замер ACK 3,416 с против 18,8 с в ревью. |
| 6. Профиль и чтение | Удаление профиля собирает адреса регистров, включая последнюю позицию, без экспорта снимка. Тип SyncReadView ограничивает доступ полями для чтения. Обычное чтение декодирует состояние за пределами пользовательской транзакции записи. Транзакция DAO вокруг запроса блоков нужна для согласованного чтения нескольких CursorWindow. |
| 7. Документация | Обновлены [контракт](../../22-sync-contract.md) и [runtime](../../24-sync-runtime.md). Перед финальным прогоном `git merge main --no-edit` завершился с кодом 0 и сообщением `Already up to date.` |

## Мутация

Временно удалили запрос удаления головы из `RoomSyncEventLog.forgetRoute`. Команда `./gradlew :app-tv:testDebugUnitTest --tests '*RoomSyncEventLogTest' --offline` на мутанте завершилась за 5 с с кодом 1 и AssertionError в строке 35. На исходной реализации отдельный JVM-прогон занял 1 мин 9 с, код 0. Установленная сборка с той же мутацией на tv34 вернула `after forgetRoute: 0 of 3 events outgoing` за 0,931 с, instrumentation code 0. Удалённая строка восстановлена, финальный прогон выполнен на исправном коде.

## Воспроизведение

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Room 2.8.5, SQLite JDBC 3.41.2.2 (только JVM-тест), kotlinx.serialization 1.13.0, coroutines 1.11.0. Эмулятор tv34, Android 14 API 34. Команды использовали только serial emulator-5592. После установки APK приложения и androidTest:

```sh
a() { adb -s emulator-5592 "$@"; }
probe() { a shell am instrument -w -r -e phase "$1" "${@:2}" app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.SyncReviewProbe; }
a shell pm clear app.plasmatv.tv.debug
probe oversize
a shell am start -W -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity
# Сравнить pidof сразу после старта и через 8 секунд.
probe verifyRecovery
a shell pm clear app.plasmatv.tv.debug
probe poison
a shell am start -W -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity
probe verifyPoison
a shell pm clear app.plasmatv.tv.debug
probe forget
probe growth -e ticks 240 -e routes 2
probe bigsnap -e ticks 350400
probe bigsnap -e ticks 800000
a shell am instrument -w -r app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.SyncCoreProbe
a shell am instrument -w -r app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.SyncRuntimeProbe
a emu kill
```

## Границы проверки

Реальный Drive, отзыв гранта и просмотр на физическом ТВ не проверялись. ТВ .94 → A02, не проверено. Проба роста проверяет сохранение на границе сеанса через API истории. Нажатия пульта, уход Activity в фон во время реального воспроизведения и визуальная оценка экрана истории отдельно не проверялись. Тела выданных событий и старые поколения продолжают занимать место. Предел 500 000 ID может вернуть QUOTA до исчерпания 32 МиБ. Карантин хранит исходные блоки до отдельного решения об очистке.

Изменённые файлы перечисляет `git diff --name-only 3819b2b..HEAD`. Продуктовые изменения относятся к Room/истории, профилям, плееру, приложению и контроллеру синхронизации, к ядру, журналу и привязке маршрута. Тестовые изменения затрагивают SyncCoreTest, RoomSyncEventLogTest, SyncReviewProbe и тестовую зависимость Gradle.

## Результаты финального прогона

| Команда | Код | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew :core:sync:test :app-tv:testDebugUnitTest` | 0 | 5 с | BUILD SUCCESSFUL. В XML-отчётах 27 + 502 теста, 0 ошибок, падений и пропусков |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0 | 1 мин 33 с | BUILD SUCCESSFUL, 148 задач |

SHA-256 установленного APK приложения совпал с результатом финальной сборки: `4da826d00738e0f00c94bb37a923fd2703bb4adccbd2a416392d8b0ebd4ab093`. На предварительном совмещённом запуске две задачи lintAnalyze для тестов сообщили FAILED. Этот предварительный клиент Gradle был завершён с кодом 143 после успешного финального прогона. Gradle daemon продолжил работу.

Все перечисленные ниже пробы на финальном APK вернули instrumentation code −1 (RESULT_OK), код adb 0.

| Фаза | Время | Вывод или проверенное значение |
| --- | --- | --- |
| oversize, verifyRecovery | 0,626 и 0,681 с | `quarantined blocks retained, watched history recovered` |
| poison, verifyPoison | 0,560 и 0,772 с | `poison discarded and new position persisted` |
| forget | 0,789 с | `route heads, sparse ACK, forgetRoute and reset passed` |
| growth | 5,096 с | `ticks=240 routes=2 sync_events=1 sync_receipts=0`, позиция при завершении попала в пакет |
| bigsnap 350400 | 16,588 с | Построение снимка 1309 мс, кодирование 426 мс, ACK реплики 3378 мс |
| bigsnap 800000 | 19,068 с | `QUOTA before snapshot allocation` |
| SyncCoreProbe | 38,459 с | PASS, включая миграцию. 4000 источников, 350 400 событий, 1000 записей, p50 2,746 мс, p95 3,612 мс |
| SyncRuntimeProbe | 4,609 с | PASS, подключение, выбор набора, обмен через имитацию Drive и перезапуск |

Эмулятор завершён командой `adb -s emulator-5592 emu kill`, вывод `OK: killing emulator, bye bye`.

## Раунд 2

Дата 2026-12-06. Ветка `contributor/fix-sync-state-startup`, продолжение `34b545e`. Владелец утвердил хранение состояния блоками, индексируемый журнал, публикацию позиции с периодом до трёх минут при непрерывном просмотре и немедленную выдачу при паузе, остановке, уходе в фон и окончании просмотра. При получении следующего тика ядро обновляет удержанную позицию и сохраняет начало трёхминутного окна. Ядро выдаёт последнюю позицию, когда пакет собирается на границе этого окна или позднее. Доставка зависит от расписания обмена и состояния маршрута. Решение записано в [реестре](../../11-decisions.md#решения), условия выдачи и восстановления уточнены в [контракте](../../22-sync-contract.md) и [runtime](../../24-sync-runtime.md).

| Пункт [ревью](../reviews/REV-FIX-SS-2.md) | Результат |
| --- | --- |
| P1-1 | `bigrow → холодный старт → chunks → tail` проверяет исходный `SQLiteBlobTooBigException`, отрицательный индекс блока в БД, живой процесс и сохранённые 4242 мс. `atomicTail` проверяет карантин и сохранение позиции в одной транзакции. |
| P1-2 | `lossSeed → холодный старт → lossVerify` подтверждает сохранение избранного и общей настройки. `oversize → verifyRecovery` проверяет восстановление отметки просмотра. Для случая без резервной копии `legacyLoss → холодный старт → tail → verifyLegacy` проверяет сохранность исходных данных и локальной позиции. |
| P2-1 | JVM-тест журнала ловит потерю головы маршрута, вставки и удаления ACK, валидации известных ID и проверки бюджета снимка. JVM и tv34 вместе ловят 12 из 12 мутаций. |
| P2-2 | `SyncRuntimeFailureTest` подтверждает обработку `SyncFailure` в области синхронизации и передачу постороннего исключения и `OutOfMemoryError` родительскому обработчику. |
| P2-3 | `dbErrors` проверяет классификацию четырёх временных исключений SQLite как ошибок для повтора. `SyncRuntimeFailureTest` и `SyncSchedulerTest` проверяют повтор запуска и обмена после временного отказа, обработку неожиданного сбоя обмена и отмену. |

Предварительно `atomicTail` не дошла до проверки из-за конфликтующей вставки в подготовленной БД. Фикстура теперь заменяет блок с индексом 0. При старте со старой повреждённой БД без резервной копии `MissingRecoveryCopy` доходил до Compose и завершал Activity. Чтение настроек и избранного теперь позволяет запуститься на локальных настройках и истории. Общие данные остаются недоступны до восстановления, а исходные блоки, маркеры миграции и привязки секретов сохраняются.

### Мутации

Каждая мутация применялась отдельно и удалялась сразу после прогона. JVM запускался командами `./gradlew :core:sync:test --tests '*SyncCoreTest'`, `./gradlew :core:sync:test --tests '*SyncRuntimeFailureTest'` или `./gradlew :app-tv:testDebugUnitTest --tests '*RoomSyncEventLogTest'`. Для M5, M6 и M12 использовались `./gradlew :app-tv:assembleDebug`, установка мутировавшего APK и соответствующая фаза пробы. Для Android Gradle и adb вернули 0, а instrumentation вернул 0 (`RESULT_CANCELED`) с сообщением о падении проверки.

| Мутация | Проверка, которая её поймала | Время, с |
| --- | --- | ---: |
| M1, порог 3 мин → 0 | `SyncCoreTest`, обе проверки выдачи позиции, Gradle exit 1 | 5,12 |
| M2, сохранение головы в `forgetRoute` | `RoomSyncEventLogTest`, Gradle exit 1 | 7,33 |
| M3, пропуск вставки ACK | `RoomSyncEventLogTest`, Gradle exit 1 | 4,41 |
| M4, сохранение ACK под головой | `RoomSyncEventLogTest`, Gradle exit 1 | 4,06 |
| M5, пропуск перемещения блоков | `oversize → verifyRecovery`, карантин отсутствует | 6,98 сборка + 4,36 установка и проба |
| M6, игнорирование `flush` при выборе ветки записи | `growth`, после конца сеанса пакет пуст | 4,60 сборка + 7,15 установка и проба |
| M7, проброс исключения из `exchangeError` | `unexpectedExchangeFailureBacksOffWhileCancellationEscapes`, Gradle exit 1 | 1,89 |
| M8, ограничение общего обработчика `initialize` до `IllegalStateException` | `initializationReportsReadFailure`, Gradle exit 1 | 3,22 |
| M9, удаление обработчика runtime | `syncHandlerRecognizesStorageAndDelegatesUnexpectedFailures`, Gradle exit 1 | 3,63 |
| M10, `containsAll` всегда истинно | `RoomSyncEventLogTest`, Gradle exit 1 | 3,94 |
| M11, отключение лимита ID и бюджета снимка | `RoomSyncEventLogTest`, Gradle exit 1 | 3,80 |
| M12, захват повреждённого черновика | `poison → verifyPoison`, `JsonDecodingException` | 4,30 сборка + 4,20 установка и проба |

### Финальные прогоны

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Room 2.8.5, SQLite JDBC 3.41.2.2, coroutines 1.11.0, kotlinx.serialization 1.13.0. Эмулятор Android 37.2.13.0, образ Android TV API 34, adb 37.0.0p1.

| Команда | Код | Время | Вывод |
| --- | ---: | ---: | --- |
| `./gradlew :core:sync:test :app-tv:testDebugUnitTest` | 0 | 3,37 с | BUILD SUCCESSFUL, 33 теста ядра и 502 теста приложения, 0 падений, ошибок и пропусков в XML. `:app-tv:testDebugUnitTest` выполнен на предыдущем прогоне этих же исходников приложения и переиспользован после добавления теста ядра. |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0 | 53,51 с | BUILD SUCCESSFUL, 148 задач |

Перед запуском `adb devices` не показал устройств. Запускали `$ANDROID_HOME/emulator/emulator -avd tv34 -port 5592 -no-window -read-only -no-snapshot -no-audio`. После установки двух APK использовали функции из раздела «Воспроизведение» выше. Холодный старт после каждой порчи проверяли командой `a shell am start -W -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity` и сравнивали PID сразу и через 5 с. Добавленные сценарии запускаются так:

```sh
a shell pm clear app.plasmatv.tv.debug
probe bigrow
# Холодный старт и сравнение PID.
probe chunks
probe tail
probe atomicTail
a shell pm clear app.plasmatv.tv.debug
probe lossSeed
# Холодный старт и сравнение PID.
probe lossVerify
for onboarded in false true; do
    a shell pm clear app.plasmatv.tv.debug
    probe legacyLoss -e onboarded "$onboarded"
    # Холодный старт и сравнение PID.
    probe tail
    probe verifyLegacy
done
probe dbErrors
probe killsim
```

| Фаза | Время, с | Вывод |
| --- | ---: | --- |
| `oversize → verifyRecovery` | 0,61 + 0,68 | Восстановлена отметка просмотра, PID сохранился |
| `bigrow → chunks → tail`, `atomicTail` | 0,58 + 0,64 + 0,59, 0,64 | `[-1:3000000] [0:417] quarantined=true`, PID сохранился, записаны 4242 мс; карантин и последняя позиция закоммичены вместе |
| `lossSeed → lossVerify` | 0,62 + 0,67 | Избранное и общая настройка восстановлены, PID сохранился |
| `legacyLoss → tail → verifyLegacy`, до и после онбординга | 0,55 + 0,70 + 0,52 и 0,55 + 0,69 + 0,51 | В обоих случаях PID сохранился, остались исходное состояние и позиция 4242 мс |
| `poison → verifyPoison`, `dbErrors` | 0,55 + 0,81, 0,50 | Отброшен непарсируемый черновик, новая позиция сохранена; временные отказы отнесены к повторяемым |
| `killsim`, `forget` | 0,73 и 0,73 | После переоткрытия БД за 1 мс до срока 0 событий, в срок 1 событие на 195 000 мс, черновиков 0; разреженный ACK и сброс маршрута прошли |
| `growth -e ticks 240 -e routes 2` | 5,27 | По одному событию каждые 12 тиков на обоих маршрутах; `sync_events=20 sync_receipts=0` до финальной записи, которая сразу попала в пакет |
| `bigsnap -e ticks 350400` | 17,26 | Снимок 1235 мс, кодирование 413 мс, ACK реплики 3290 мс |
| `bigsnap -e ticks 800000` | 18,56 | `QUOTA before snapshot allocation` |
| `SyncCoreProbe` | 31,46 | PASS, миграция и перезапуск; 4000 источников, 350 400 событий, 1000 записей, p50 2,712 мс, p95 3,546 мс |
| `SyncRuntimeProbe` | 4,62 | PASS, подключение, выбор набора, обмен через имитацию Drive и перезапуск |

Все 24 запуска instrumentation в этой таблице вернули `RESULT_OK` (−1), adb exit 0.

Дополнительная проверка на том же tv34 использовала синтетический `app-tv/src/androidTest/assets/bridge-video.mkv`. Сервер запущен командой `python3 -I scripts/playback/flaky-server.py /tmp/fix-ss3/media --bind 127.0.0.1 --port 18092` после копирования файла в этот каталог. Команда для обеих фаз — `a shell am instrument -w -r -e phase <play|resume> -e url http://10.0.2.2:18092/bridge-video.mkv app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe`.

- Предварительный `HistoryProbe play` вернул `saved=null` за 7,82 с, `resume` затем вернул `nothing saved by the previous process` за 0,53 с. Обе фазы вернули instrumentation code 0 при adb exit 0. Без видеоповерхности проба не получала первый кадр и не начинала записи истории. Фикстура `play` теперь подключает поверхность и проверяет выдачу в пакет сразу после паузы, ухода в фон через `PlaybackController.stop()` и закрытия плеера.
- Повторная команда сборки обоих APK и lint после правки пробы вернула 0 за 8,90 с, BUILD SUCCESSFUL. `HistoryProbe play` прошла за 4,47 с, в пакетах позиции 61 042 мс на паузе, 62 080 мс при уходе в фон и 62 133 мс при закрытии. `resume` прошла за 3,48 с с возобновлением от 57 133 мс, `journal` за 0,98 с с 16 событиями и отметками просмотра. Во всех трёх фазах instrumentation code −1, adb exit 0. SHA-256 установленных APK приложения и пробы совпали с локальными файлами сборки.

Идентификатор схемы v9 `345f563481a15254484784c66650de32`. `git diff 6120946 -- app-tv/schemas` пуст. Новое поле срока публикации добавлено только в локальный JSON состояния. Wire v1 сохранён по diff, миграция v7 до текущей версии проверена в `SyncCoreProbe`.

Эмулятор завершён командой `adb -s emulator-5592 emu kill` (0,004 с, exit 0, `OK: killing emulator, bye bye`). Последующий `adb devices` пуст. Перед коммитом `git merge main` вернул 0 и `Already up to date.` на `9fc4f47`. `git diff --check` и проверка ссылок в четырёх изменённых документах прошли.

## Раунд 3

Дата 2026-12-06. Ветка `contributor/fix-sync-state-startup`, ревью [REV-FIX-SS-3](../reviews/REV-FIX-SS-3.md) влито fast-forward до `d9c7c72`.

F1. При повреждении старого состояния, созданного до резервного копирования, исходные блоки атомарно переносятся в карантин. Room пересобирает новую локальную группу из материализованных истории и профилей, снимает привязки провайдеров и сбрасывает журнал прежней группы. Данные только из повреждённого состояния считаются потерянными. Лог указывает на отсутствие пригодной копии и необходимость повторного подключения. При наличии копии по-прежнему восстанавливаются общие регистры.

F2. Пробы `legacyProfileStartup` и `legacyLanguage` вызывают репозитории первыми на отдельных старых повреждённых БД. Первая проверяет выбор локального профиля и карантин. Вторая проверяет карантин, язык по умолчанию `ru-RU` и чтение записанного `en-US`. Прежние обработчики `MissingRecoveryCopy` заменены восстановлением в общем слое хранения.

F3 описан в [спецификации runtime](../../24-sync-runtime.md). [Реестр](../../11-decisions.md#решения) уточняет атрибуцию решений от 2026-12-06, включая запись предыдущего раунда. Владелец определил период публикации позиции и события немедленной выдачи. Хранение блоками, журнал и карантин с автовосстановлением решил координатор.

### Проверки

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Room 2.8.5. Время ниже по хосту. Эмулятор 37.2.13.0, `tv34` на Android 14, API 34, ABI x86. Запуск после пустого `adb devices` командой `$ANDROID_HOME/emulator/emulator -avd tv34 -port 5592 -no-window -no-snapshot-save`. Установлены debug APK приложения и инструментации через `adb -s emulator-5592 install -r`.

| Проверка | Код | Время | Результат |
| --- | ---: | ---: | --- |
| `./gradlew :core:sync:test --rerun :app-tv:testDebugUnitTest --rerun :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug --offline` | 0 | 24,83 с | 33 теста ядра, 502 теста приложения, 0 падений, ошибок и пропусков. Обе сборки и lint прошли. |
| `probe legacyLoss -e onboarded true` → холодный старт → `probe sharedWrite`, `probe verifyLegacy -e onboarded true`, `probe tail`, новые пробы, `probe atomicTail`, `probe lossSeed` → холодный старт → `probe lossVerify`, `SyncCoreProbe`, `SyncRuntimeProbe`, затем холодный старт после `probe legacyLoss -e onboarded false` | 0 | 67,44 с | Инструментации вернули `INSTRUMENTATION_CODE: -1` (успех). Shared write — ok, повреждённый блок в карантине, история восстановлена, связь удалена, позиция 4242 мс. Избранное и настройки из копии пережили карантин. Обе новые пробы прошли, ядро подтвердило миграцию крупного состояния v7, runtime прошёл обмен с имитацией Drive. |

Для холодного старта использовались команды `a shell am force-stop app.plasmatv.tv.debug` и `a shell am start -W -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity`. Проверка сравнивала PID до и после паузы 4 с. Между независимыми сценариями данные debug-приложения очищались через `a shell pm clear app.plasmatv.tv.debug`. Функции `a` и `probe` приведены в разделе «Воспроизведение». В `adb logcat` зафиксировано `no usable recovery copy, restoring local history and profiles only. Sync providers require reconnection.`

В онбординге после повреждения старой БД через `adb shell input keyevent` выбраны «Далее» и «Пропустить — настроить с нуля», введено имя `Profile42` через `adb shell input text`. Нажатие «Далее» на шаге профиля открыло шаг 4, затем пройдены шаг 5 и «Начать смотреть». На главном экране до и после холодного старта `uiautomator dump` показал ожидаемое сообщение «Каталог не настроен» для debug APK без ключа TMDB. После перезапуска `verifyLegacy` и `sharedWrite` снова прошли. Финальный шаг, повторный старт и две пробы заняли 12,06 с, код 0.

Для проверки чувствительности проб временно убраны чтение общего состояния из `ProfileRepository.initialize` и чтение языка из `SettingsRepository.language` (возврат постоянного `ru-RU`). Мутант собран командой `./gradlew :app-tv:assembleDebug --offline` за 12,78 с, код 0. На мутанте обе пробы вернули `Check failed` и `INSTRUMENTATION_CODE: 0`. После восстановления исходников, сборки и переустановки обе пробы вернули `INSTRUMENTATION_CODE: -1`. Две отрицательные пробы, переустановка и две положительные заняли 6,10 с, код сценария 0.

Изменены `SharedSyncStore.kt`, `HistoryDatabase.kt`, `ProfileRepository.kt`, `SettingsRepository.kt`, `FavoritesRepository.kt`, `SyncReviewProbe.kt` и три документа раунда. `git diff 6120946 -- app-tv/schemas` пуст. Откат APK и живой Google Drive не проверялись. Физический ТВ → A02, не проверено.

Команда `adb -s emulator-5592 emu kill` завершилась кодом 0 за 0,004 с и вернула `OK: killing emulator, bye bye`. После выхода эмулятора `adb devices` пуст.

Затронуты `SyncCore.kt`, `Protocol.kt`, `SharedSyncStore.kt`, `SettingsRepository.kt`, `FavoritesRepository.kt`, JVM-тесты `SyncCoreTest.kt` и `SyncRuntimeFailureTest.kt`, пробы `SyncReviewProbe.kt` и `HistoryProbe.kt`, документы 11, 22, 24 и этот отчёт.

Живой Drive и обмен двух физических ТВ не проверялись. Конец сеанса проверен через API истории, уход в фон — через контроллер плеера без переключения реальной Activity. Реальные отказы диска и блокировки SQLite заменены синтетическими исключениями. Физический Google TV, 4K HDR, HDR/DV/AFR и читаемость с дивана → A02, не проверено.
