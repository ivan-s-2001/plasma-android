# REV-FLAKY-SYNC-P3 — ревью ветки `q-flaky`

Дата: 2026-12-15. Ветка: `q-flaky` (`53d804fb..6f2b946f`, 4 коммита, 11 файлов).
Отчёт автора: [FLAKY-SYNC-P3.md](FLAKY-SYNC-P3.md).

## 1. Вердикт

**`fix`** — продуктовые правки P3 (`3d5b1c36`) корректны и не нарушают инварианты B2, `awaitQuiet` не прячет продуктовую гонку потери данных, но есть 3 дешёвых P2-дефекта в тестах (выжившая мутация M3 для `PlasmaSyncController`, ретрай поверх проверки `server.stop()` в `HttpTransportTest`, незакрытое двойное пробуждение `seed` в `DriveCloudCapTest`).

## 2. Критерии приёмки

| Пункт | Статус | Файлы |
| --- | --- | --- |
| 1. Детерминизация `EventsTest` | Выполнено | `remote/server/src/test/kotlin/app/plasmatv/remote/server/RemoteServerTest.kt:130-170` |
| 1. Детерминизация `SwitchWatcherTest` | Выполнено | `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt:308-318` |
| 1. Детерминизация `SecondTvDatasetSwitchTest` (проверка `awaitQuiet` на скрытую гонку) | Выполнено (с замечанием P3) | `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/SecondTvDatasetSwitchTest.kt:90-103,280-281` |
| 1. Детерминизация `HttpTransportTest` | Частично (P2-2) | `remote/server/src/test/kotlin/app/plasmatv/remote/server/RemoteServerTest.kt:188-220` |
| 1. Детерминизация `DriveCloudCapTest` | Частично (P2-3) | `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveCloudCapTest.kt:413-420` |
| 2. Продуктовая правка `YandexDiskStorage` (409 не-JSON) | Выполнено | `providers/sync/yandex-disk/src/main/kotlin/app/plasmatv/providers/sync/yandexdisk/YandexDiskStorage.kt:153-155` |
| 2. Продуктовая правка `CloudPublications` (удалён `forceSnapshot`) | Выполнено | `providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt:48-50,90` |
| 2. Продуктовая правка `CloudSyncController` (`CancellationException`) | Выполнено | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt:227-228` |
| 2. Продуктовая правка `PlasmaSyncController` (`CancellationException`) | Частично — код корректен, тест отсутствует (P2-1) | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt:129-130` |
| 3. Мутации продуктовых правок | Выполнено: M1, M2, M4 убиты; M3 выжила | См. раздел 5 |
| 4. Гейт JVM-тестов | Выполнено (exit 0) | См. раздел 4 |

## 3. Находки

### P2-1 | ПОДТВЕРЖДЕНО | `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt:129-130`
- **Сценарий → результат:** в `PlasmaSyncController.waitingQuestion()` добавлен перехват `catch (e: CancellationException) { throw e }`, чтобы отмена не перезаписывала `mutableError` через `exchangeError(e)`. При откате этой правки (мутация M3) ни один тест не падает — регрессия в `PlasmaSyncController` тестами не ловится.
- **Свидетельство:** мутация M3 (удалены строки 129–130 в `PlasmaSyncController.kt`) → `./gradlew :app-tv:testDebugUnitTest --tests '*PlasmaSync*' --tests '*Switch*' --rerun` завершилась с `BUILD SUCCESSFUL in 11s` (exit 0).
- **Что исправить:** добавить юнит-тест на отмену `PlasmaSyncController.waitingQuestion()` в полёте, проверяющий, что `CancellationException` пробрасывается, а `controller.error.value` не перезаписывается ошибкой обмена; убедиться, что тест падает при откате строк 129–130.

### P2-2 | ВЕРОЯТНО | `remote/server/src/test/kotlin/app/plasmatv/remote/server/RemoteServerTest.kt:205-210`
- **Сценарий → результат:** проверка освобождения сокета после `server.stop()` (`java.net.ServerSocket(actual).use { assertTrue(it.isBound) }`, строка 207) находится внутри блока `try { ... } catch (e: java.net.BindException)` цикла `repeat(PORT_ATTEMPTS)` (20 попыток). Если в `RemoteServer.stop()` появится вероятностная гонка асинхронного закрытия слушателя (например, порт освобождается позже в 50–80% запусков), цикл поглотит `BindException` и повторит тест до успеха, маскируя продуктовую гонку. При детерминированном баге `stop()` тест упадёт, но после 20 лишних попыток и с вводящим в заблуждение сообщением `No free port pair after 20 attempts`.
- **Свидетельство:** `RemoteServerTest.kt:205-210`:
  `server.stop(); stopped = true; java.net.ServerSocket(actual).use { assertTrue(it.isBound) }` находится в том же `try`, что и зонд `fallback = ServerSocket(occupied + 1)` (строка 201), и ловится общим `catch (e: java.net.BindException)` (строка 209).
- **Что исправить:** вынести `server.stop()` и `java.net.ServerSocket(actual).use { assertTrue(it.isBound) }` за пределы `catch (BindException)` (повторять только подбор свободной пары портов и `server.start`), чтобы `BindException` после `stop()` сразу ронял тест.

### P2-3 | ВЕРОЯТНО | `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveCloudCapTest.kt:413-420`
- **Сценарий → результат:** тест ждёт `seed.runtime.status.value["google"]?.lastSuccessMs != null` на основании допущения из комментария (строка 413): *«exchanges in the background exactly once»*. Но `seed.route.connect()` вызывает `RouteConnection.attach(link, resume = true)` → `SyncRuntime.install()` (`core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt:162-163`), который будит воркер **дважды** (`Worker.start()` + `worker.resume()`). Под нагрузкой 1-й проход выставляет `lastSuccessMs != null` до запуска 2-го прохода; тест кладёт 20 пакетов `fat-$it` (строка 424), после чего 2-й проход `seed` успевает их скачать и ломает `drive.packets.values.all { it.downloads.isEmpty() }` (строка 429) или `content.all { it == 1 }` (строка 434).
- **Свидетельство:** `SyncRuntime.kt:162-163` (`updateProviders` → `Worker.start()` → `wake.trySend`, затем `if (resume) worker.resume(provider.id)` → `wake.trySend`) — тот же механизм, что задокументирован автором в `SecondTvDatasetSwitchTest.kt:85-88`. В `DriveCloudCapTest.kt` объект `seed` после чтения `cloudGeneration` (строка 421) больше не используется.
- **Что исправить:** останавливать `seed.shutdown()` после чтения `cloudGeneration` и до посева `fat-$it` (строка 422), что детерминированно исключит любые фоновые обращения `seed` без ожидания по времени.

### P3-1 | ВЕРОЯТНО | `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/SecondTvDatasetSwitchTest.kt:90-103`
- **Анализ `awaitQuiet(stableMs = 250)` (отдельный вопрос задачи):**
  - **Скрытая продуктовая гонка потери данных / нарушения B2:** **не обнаружена.** Гонка 1 была гонкой подготовки теста (создание избранного до окончания начального обмена); гонка 2 вызвана двойным пробуждением воркера в `SyncRuntime.install` (`SyncRuntime.kt:162-163`), из-за которого 2-й идемпотентный проход обновлял `ProviderStatus` и обманывал `awaitNewSettled` (`status != before`) раньше вызова `syncNow()`. На целостность данных и инварианты B2 (снимок/дельты, HLC, tombstones) лишний идемпотентный проход при `connect()` не влияет.
  - **Замечание P3:** окно `stableMs = 250` остаётся временной эвристикой (удлиняет класс с ~6 с до ~12 с) вокруг предсуществующего двойного пробуждения в `SyncRuntime.install`. Устранение лишнего `wake.trySend` при первичном `attach` (вне объёма этой ветки) убрало бы и второй лишний обмен в продукте, и необходимость в окне 250 мс.

## 4. Прогоны

| Команда | Код выхода | Время | Итог |
| --- | --- | --- | --- |
| `./gradlew :core:sync:test --rerun :providers:sync:yandex-disk:test --rerun :providers:sync:google-drive:test --rerun :providers:sync:object-store:test --rerun :remote:server:test --rerun` | 0 | 11m 6s | BUILD SUCCESSFUL; все 5 JVM-модулей выполнены заново и зелены |
| `./gradlew :app-tv:testDebugUnitTest --tests '*Sync*' --tests '*Switch*' --tests '*Cloud*' --rerun` | 0 | 42s | BUILD SUCCESSFUL; все выбранные тесты `:app-tv` зелены |

*(Примечание: первый комбинированный прогон всех 6 задач с общим `--tests` завершился падением Gradle-демона на 40-й секунде — `Gradle build daemon disappeared unexpectedly`; раздельный прогон 5 JVM-модулей и `:app-tv` прошёл чисто.)*

## 5. Мутации

| ID | Мутация | Команда | Результат |
| --- | --- | --- | --- |
| M1 | Откат `runCatching` в `YandexDiskStorage.alreadyExists` (`YandexDiskStorage.kt:154-155`) | `./gradlew :providers:sync:yandex-disk:test --tests '*YandexDiskStorageTest*' --rerun` | **УБИТА** (exit 1, 8s): `YandexDiskStorageTest > aConflictWithANonJsonBodyIsNotInvalidData FAILED` (`SyncFailure`, 16 tests, 1 failed) |
| M2 | Удаление `catch (e: CancellationException) { throw e }` в `CloudSyncController.waitingQuestion` (`CloudSyncController.kt:227-228`) | `./gradlew :app-tv:testDebugUnitTest --tests '*CloudWaitingQuestionTest*' --rerun` | **УБИТА** (exit 1, 11s): `CloudWaitingQuestionTest > a cancelled comparison keeps the pending question FAILED` (10 tests, 1 failed) |
| M3 | Удаление `catch (e: CancellationException) { throw e }` в `PlasmaSyncController.waitingQuestion` (`PlasmaSyncController.kt:129-130`) | `./gradlew :app-tv:testDebugUnitTest --tests '*PlasmaSync*' --tests '*Switch*' --rerun` | **ВЫЖИЛА** (exit 0, 11s) → находка P2-1 |
| M4 | Удаление `writer.reserved == writer.verified` из `canAppend` в `CloudPublications.kt:95` (проверка инварианта после удаления `forceSnapshot`) | `./gradlew :providers:sync:object-store:test --tests '*CloudPublicationsTest*' --rerun` | **УБИТА** (exit 1, 2s): `CloudPublicationsTest > interruption after reserving leaves a durable gap and forces a full publication FAILED` (10 tests, 1 failed) |

Все мутации откачены (`git checkout -- ...`), рабочее дерево чисто перед коммитом отчёта.

## 6. Визуальная проверка

Не применима: UI и макеты не изменялись.

## 7. Честность отчёта автора

| Заявление в `FLAKY-SYNC-P3.md` | Факт |
| --- | --- |
| Строка 26: «`HttpTransportTest`: гонка с ОС за освобождение порта после остановки сервера. Фикс: `stop()` до проверки освобождения порта и зонд с повтором (20 попыток).» | Неточность: `server.stop()` уже стоял до `ServerSocket(actual).use` в `main`. Исправлялась гонка занятости `occupied + 1` внешним процессом; при этом `ServerSocket(actual).use` попал внутрь `catch (BindException)` (P2-2). |
| Строка 19–20: «три правки P3 (`3d5b1c36`), каждая с красным тестом там, где он применим» | Частично: для `YandexDiskStorage` и `CloudSyncController` красные тесты есть (M1, M2 убиты), для `CloudPublications` инвариант покрыт существующим тестом (M4 убита), но для `PlasmaSyncController` тест отсутствует (M3 выжила — P2-1). |
| Строки 107–108: гейты зелёные | Подтверждено собственным прогоном с `--rerun` (раздел 4). |
| Строки 110–120: «Что НЕ проверено» (отсутствие лога гонки 1, единичная ловля гонки 2, без эмулятора/ТВ/реальных облаков) | Честно и без замалчивания. |

## 8. Вопросы и вне объёма

- **Вне объёма:** двойное пробуждение воркера при `attach` (`core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt:162-163` + `SyncScheduler.kt:89,102-104`) — предсуществующая особенность продукта, вызывает лишний идемпотентный начальный обмен при `connect()`.

## 9. Что не проверено

- Стресс-прогоны под CPU-нагрузкой (20× / 60×) не перезапускались в рамках ревью — проверена корректность синхронизации по коду и одиночные `--rerun` прогоны всех затронутых модулей.
- Полный `./gradlew test`, сборка APK, lint, эмулятор `tv34`, физические ТВ и реальные облака не запускались (по условиям задачи).
