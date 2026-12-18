# FLAKY-AND-SYNC-P3 — пять нестабильных тестов и правки Sync P3 из ревью

Дата: 2026-12-15. Ветка `q-flaky`; коммиты задачи от `a7409204` (родитель `53d804fb`).
Задача: FLAKY-AND-SYNC-P3 (task_86c87fb0a4f0, dispatch ctx_d00d6d876685, run run_110e59dc40f5; координатор;
посередине задачи координатор добавил `SecondTvDatasetSwitchTest` в пункт 1 — сообщение msg_06aed15595a2,
ответ msg_e35326a3b514). Пункт 1 — детерминировать нестабильные
тесты, доказав подряд зелёные прогоны под параллельной нагрузкой; пункт 2 — правки P3 из ревью
`review-cloud-fix-checks` (REV-CLOUD-FIX P3-1, P3-2) и `review-tv-bug-1-2`
(REV-TV-BUG-1-2 P2-1, P3-1). Коммиты: `a7409204` (пункт 1, четыре теста), `3d5b1c36` (пункт 2),
`0d393916` (пункт 1, расширение — `SecondTvDatasetSwitchTest`), коммит отчёта (этот файл). Пуша не было,
слияния в main не было; TV (<адрес ТВ>) и реальные облака/аккаунты не трогались; эмулятор не
использовался (условие задачи); `./gradlew --stop` не запускался.

## Итог

Пункт 1: четыре нестабильных теста детерминированы (`a7409204`), каждый — 20/20 подряд под 4 busy-loop
загрузчиками (12 CPU); дополнительно `SecondTvDatasetSwitchTest` (добавлен координатором): две гонки под
нагрузкой, обе закрыты (`0d393916`), доказательство — **60/60 подряд** под 8 busy-loop загрузчиками. Пункт 2: три правки
P3 (`3d5b1c36`), каждая с красным тестом там, где он применим: терпимый разбор 409 Яндекса, удаление
избыточного `forceSnapshot`, проброс `CancellationException` в `waitingQuestion`. Полный гейт пройден дважды:
на `3d5b1c36` (12m 27s, exit 0) и на `0d393916` (финальный, см. ниже).

## Пункт 1 — четыре теста (`a7409204`)

1. `HttpTransportTest.occupied port falls back` (`:remote:server`, вложенный класс `RemoteServerTest.kt`):
   гонка с ОС за освобождение порта после остановки сервера. Фикс: `stop()` до проверки освобождения порта
   и зонд с повтором (20 попыток).
2. `EventsTest` (`:remote:server`, вложенный класс `RemoteServerTest.kt`): `delay(30)` заменён на
   publishProbe, сигналы через `CompletableDeferred`, относительные последовательности, таймауты 15 с.
3. `SwitchWatcherTest.a failed comparison ...` (`:app-tv`): unconfined-коллектор waiting на всё время
   эпизода (REV-TV-BUG-1-2 P2-1); фикс ловит мутацию M1 (вопрос с `group=null`).
4. `DriveCloudCapTest.the question asks nothing ...` (`:providers:sync:google-drive`): ожидание фонового
   обмена seed-воркера до посева журнала — устранена гонка подсчёта загрузок под нагрузкой.

Доказательство: `/tmp/opencode/flaky-proof.sh` — 4 теста × 20 прогонов под 4 busy-loop загрузчиками;
лог `/tmp/opencode/flaky-proof.log` (завершён 2026-12-15 02:42:14 +05): строк FAILED нет — 80/80.

## Пункт 1 (расширение) — SecondTvDatasetSwitchTest (`0d393916`)

Класс падал единично в полном прогоне ревьюера (сообщение координатора msg_06aed15595a2), изолированно
проходился за 8 с. Тесты строят реальный `SyncRuntime` с in-memory фикстурами (`Objects`/`Drive`). У стора
Рига `revisions = emptyFlow()`, поэтому `core.change` НЕ будит воркер — будят только install/syncNow/
onNetworkChanged/60 s idle; избранное уходит сразу.

### Гонка 1 — «the second TV silently folds and carries its unsent changes»

Избранное ТВ2 создавалось после `connect()`. Фоновый начальный обмен воркера успевал дойти до `nextBatch`
и отправить+подтвердить его в старое поколение; свёртка больше не предлагала изменение — падало
«the carried change reached the cloud». Воспроизведено под нагрузкой до правки (вывод ловли стёрт ротацией
истории шеллов OpenCode). Фикс: `awaitQuiet` ДО создания изменения — пока ТВ2 офлайн, воркер не будится,
изменение остаётся неотправленным и детерминированно переносится в новое поколение.

### Гонка 2 — «the second TV without unsent changes still accepts the new generation silently»

Поймана под нагрузкой 2026-12-15 03:14:24 +05 (XML timestamp 2026-12-14T22:14:24Z), итерация 13 цикла из 30
(цикл остановлен на ловле): `assertEquals("TV2 accepted the new generation", …)` — ожидалось
`(cloud-home, f98c7976-2b07-405a-bdf9-df4d28b678a3)`, получено `(cloud-home, 5e076af8-d709-4828-b8ae-9b2be07b87aa)`;
`5e076af8` — поколение seed'а, ТВ2 так и не свернулся.

Причина: `SyncRuntime.attachDestination` → `install` будит воркер ДВАЖДЫ: `Worker.start()` → `wake.trySend`
и `install` → `worker.resume()` → `wake.trySend` (resume=true на пути connect). Под нагрузкой корутина
воркера успевала между двумя пробуждениями и делала второй начальный проход. `awaitQuiet` возвращался на
первом не-RUNNING-опросе — он мог попасть в окно между passes: `before` снималось до чужого прохода,
`awaitNewSettled` ловил устаревший статус, ТВ2 оставался на старом поколении. Частота до правки: 1 падение
на ~60 прогонов под нагрузкой (~1.7%); collection-прогон 30× (03:21:33–03:22:51 +05, 8 busy-loop) — 0 падений.

Фикс: `awaitQuiet` требует, кроме тишины, неизменности фокус-статусов (`ids.associateWith { now[it] }`)
в течение `stableMs = 250` — это доказывает отсутствие отложенного прохода перед чтением статуса и обменом.
Утверждения не ослаблены, таймауты не увеличивались; увеличилось только ожидание (класс изолированно ~6 с → ~12 с).

## Пункт 2 — Sync P3 (`3d5b1c36`)

1. REV-CLOUD-FIX P3-1 (Яндекс): `alreadyExists` — 409 с не-JSON/пустым телом разбирается терпимо
   (`runCatching`): «нет родителя», папка создаётся, загрузка повторяется, а не INVALID_DATA. Красный тест
   `aConflictWithANonJsonBodyIsNotInvalidData` (YandexDiskStorageTest) красный→зелёный; класс 16/16.
2. REV-CLOUD-FIX P3-2 (эквивалент мутации M6): убран избыточный флаг `forceSnapshot` из CloudPublications —
   `reserved > verified` уже делает `canAppend` ложным. Тесты `:providers:sync:object-store` зелены
   (CloudPublicationsTest 10 + ReviewB2ProbeTest 2).
3. REV-TV-BUG-1-2 P3-1: `waitingQuestion` (CloudSyncController и PlasmaSyncController) пробрасывает
   `CancellationException` до записи `mutableError` и очистки `pendingQuestion`. Красный тест
   `a cancelled comparison keeps the pending question` (count inspect без повторного сравнения,
   CloudWaitingQuestionTest) красный→зелёный; класс 10/10.

## Воспроизведение (до фикса)

| Фаза | Команда | Итог |
| --- | --- | --- |
| Полный прогон ревьюера | — (сообщение координатора msg_06aed15595a2) | `SecondTvDatasetSwitchTest` упал; изолированно прошёл за 8 с |
| Цикл репродукции, 8 busy-loop | `./gradlew :providers:sync:google-drive:test --tests '*SecondTvDatasetSwitchTest*' --rerun` × N, стоп на первом падении | гонка 1 — поймана до правок (вывод ловли стёрт ротацией истории шеллов); гонка 2 — итерация 13, 2026-12-15 03:14:24 +05 |
| Collection 30×, 8 busy-loop | та же команда, все 30 прогонов, разбор XML (`parse-failures.py`) | 0 падений (частота гонки ~1.7%), 03:21:33–03:22:51 +05 |

Вывод: без нагрузки класс устойчив, под CPU-нагрузкой гонки вскрываются единично — совпадает с историей
(падал только в полном прогоне под параллельной загрузкой).

## Доказательство

- Пункт 1: 80/80 (4 теста × 20, 4 busy-loop, 12 CPU) — `/tmp/opencode/flaky-proof.log`, строк FAILED нет,
  завершён 2026-12-15 02:42:14 +05; коммит `a7409204` 02:44:14 +05.
- `SecondTvDatasetSwitchTest`: `/tmp/opencode/second-tv-repro.sh 30` дважды под 8 busy-loop загрузчиками —
  **60/60 exit 0**, партии 03:39:49–03:42:18 и 03:45:55–03:48:21 +05; обе партии включают итерацию 13 —
  место, где гонка 2 ловилась до правки. Коммит `0d393916` 03:52:29 +05.

## Гейты

| HEAD | Команда | Итог |
| --- | --- | --- |
| `3d5b1c36` | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | BUILD SUCCESSFUL in 12m 27s, exit 0, 2026-12-15 02:52:57–03:05:24 +05; `SecondTvDatasetSwitchTest` в этом прогоне прошёл — подтверждение флейка (единично в полном прогоне, изолированно зелёный) |
| `0d393916` | та же команда | BUILD SUCCESSFUL in 11m 11s, exit 0, 2026-12-15 03:53:25–04:04:36 +05; 229 задач: 3 выполнены (`:providers:sync:google-drive:test`, `:app-tv:lintDebug`, `:app-tv:compileDebugAndroidTestKotlin` — тест-класс изменён), 226 up-to-date; `SecondTvDatasetSwitchTest` зелёный |

## Что НЕ проверено

- Гонка 2 детерминированно не воспроизводится (зависит от чередования планировщика); фикс обоснован
  аргументом стабильного окна и 60 зелёными прогонами под нагрузкой, его «красная фаза» — единичная ловля
  03:14:24 +05, а не повторяемый тест.
- Вывод ловли гонки 1 стёрт ротацией истории шеллов OpenCode; механизм и фикс задокументированы в коммите
  `0d393916`.
- Аппаратный прогон (целевой ТВ) и эмулятор tv34 — не выполнялись (условие задачи: эмулятор не нужен);
  правки в тестах и логике синхронизации, не в рендере; аппаратные пункты → A02, не проверено.
- Реальные облачные аккаунты (Google Drive/Яндекс/OneDrive) — запрещены условиями задачи; продуктовые пути
  проверены только JVM-тестами с фикстурами.

## Инструменты

JDK 21.0.13.1 (Arch Linux), Gradle 9.9.1, Kotlin 2.4.21, kotlinx-coroutines 1.11.0; Linux, 12 ядер;
CPU-нагрузка — busy-loops в bash (4 — пункт 1, 8 — `SecondTvDatasetSwitchTest`). Скрипты и логи:
`/tmp/opencode/` (`flaky-proof.sh`/`flaky-proof.log`, `second-tv-repro.sh`/`second-tv-repro.log`,
`second-tv-collect.sh`/`second-tv-collect.log`, `parse-failures.py`). Эмулятор не использовался.

## Риски и оставшиеся вопросы

- Двойное пробуждение при attach (`SyncScheduler.start` + `resume`) осталось в продукте: тест теперь
  терпимо его через стабильное окно, но воркер по-прежнему делает второй начальный проход при connect.
  Если лишний обмен станет продуктовой проблемой — отдельная задача.
- Стабильное окно `awaitQuiet` удлиняет класс (~6 с → ~12 с изолированно) — приемлемо для теста; таймауты
  и утверждения не менялись.
- Сюита останется чувствительной к настоящим регрессиям под нагрузкой — это назначение циклов доказательства.

## Изменённые файлы

1. `remote/server/src/test/kotlin/app/plasmatv/remote/server/RemoteServerTest.kt` — HttpTransportTest и
   EventsTest (коммит `a7409204`).
2. `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt` — unconfined-коллектор (`a7409204`).
3. `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveCloudCapTest.kt` —
   ожидание фонового обмена seed-воркера (`a7409204`).
4. `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt` — `CancellationException` в
   `waitingQuestion` (коммит `3d5b1c36`).
5. `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt` — то же (`3d5b1c36`).
6. `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/CloudWaitingQuestionTest.kt` — красный тест (`3d5b1c36`).
7. `providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt` —
   убран `forceSnapshot` (`3d5b1c36`).
8. `providers/sync/yandex-disk/src/main/kotlin/app/plasmatv/providers/sync/yandexdisk/YandexDiskStorage.kt` —
   терпимый разбор 409 (`3d5b1c36`).
9. `providers/sync/yandex-disk/src/test/kotlin/app/plasmatv/providers/sync/yandexdisk/YandexDiskStorageTest.kt` —
   красный тест (`3d5b1c36`).
10. `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/SecondTvDatasetSwitchTest.kt` —
    `awaitQuiet` до создания изменения + стабильное окно (коммит `0d393916`).
11. `docs/agents/reports/FLAKY-SYNC-P3.md` — этот отчёт.

## Ревью REV-FLAKY-SYNC-P3 — правки P2-1, P2-2, P2-3 (2026-12-15)

Ревью: [REV-FLAKY-SYNC-P3.md](REV-FLAKY-SYNC-P3.md) (коммит `e287c2f8`). Закрыты P2-1, P2-2, P2-3; P3-1 не тронут (двойное пробуждение при attach — вне объёма ветки).

### P2-1 — тест отмены PlasmaSyncController.waitingQuestion

Добавлен тест `a cancelled comparison keeps the waiting state` (PlasmaSyncSwitchWindowTest): сравнение
висит на воротах `inspect`, вызывающий отменяется; проверяется, что `CancellationException` пробрасывается
(`second.isCancelled`), `controller.error` сохраняет `INITIAL_CHOICE_REQUIRED`, набор не заменён. Watcher в
тесте отключён (`open(withWatcher = false)`): его `episode()` звал бы `inspect` в фоне и занял бы ворота и
lock контроллера до вызова теста.

**Мутация M3 (удаление `catch (e: CancellationException) { throw e }`, PlasmaSyncController.kt:129–130) —
выживает, и это эквивалентная мутация, а не дефект теста.** `exchangeError(e)` (core/sync Providers.kt:37–38)
сам пробрасывает `CancellationException` (`is CancellationException -> throw e`) ДО присвоения
`mutableError.value = reason`, поэтому без явного catch отмена так же пробрасывается, а ошибка не
перезаписывается. В отличие от `CloudSyncController`, где общий catch сначала обнуляет `pendingQuestion`
(поэтому M2 убита там), у `PlasmaSyncController` нет наблюдаемого состояния до `exchangeError` — разницы нет.
Эмпирически: мутация применена и скомпилирована, тест зелёный (XML 2026-12-15 04:35:31 +05, 2 теста, 0
падений), код восстановлен (git diff чист). Убить M3 без изменения продуктового кода невозможно; тест
фиксирует контракт (отмена — не сбой обмена) и поймает регрессию, если `exchangeError` перестанет
пробрасывать отмену или порядок catch изменится.

### P2-2 — HttpTransportTest: проверка освобождения порта вне retry

`occupied port falls back and shutdown releases listener`: повторяются только подбор свободной пары портов и
`server.start` (20 попыток), но `server.stop()` и проверка `ServerSocket(actual).use { assertTrue(it.isBound) }`
вынесены за пределы `catch (BindException)` — BindException после `stop()` это продуктовая гонка завершения, а
не занятый порт, и теперь роняет тест сразу, а не маскируется 20 повторами с вводящим в заблуждение
сообщением.

### P2-3 — DriveCloudCapTest: ожидание всех пробуждений seed

`the question asks nothing and the answer downloads each object exactly once`: ожидание `lastSuccessMs != null`
заменено на `awaitSeedQuiet` — тишина воркера (есть попытка, нет RUNNING) И неизменность статуса 250 мс.
attach будит воркер дважды (`SyncScheduler.start` + `resume`); пробуждения схлопываются в один проход или идут
двумя, и `lastSuccessMs` доказывает только первый; стабильное окно доказывает отсутствие отложенного прохода
до посева журнала (тот же паттерн, что `awaitQuiet` в SecondTvDatasetSwitchTest). Утверждения не ослаблены.

### Прогоны (20 подряд с --rerun)

| Тест | Прогоны | Результат |
| --- | --- | --- |
| P2-1 `a cancelled comparison keeps the waiting state` | 20× `--rerun` | 20/20, exit 0 |
| P2-2 `occupied port falls back and shutdown releases listener` | 20× `--rerun` | 20/20, exit 0 |
| P2-3 `the question asks nothing and the answer downloads each object exactly once` | 20× `--rerun` | 20/20, exit 0 |

Окно прогонов: 2026-12-15 04:36:47–04:38:12 +05; в логе 60 `BUILD SUCCESSFUL`, 0 `FAILED`
(`:app-tv:testDebugUnitTest`, `:remote:server:test`, `:providers:sync:google-drive:test` с адресными фильтрами).

### Гейт

`./gradlew :app-tv:testDebugUnitTest :remote:server:test :providers:sync:google-drive:test` — BUILD
SUCCESSFUL за 11m 42s, exit 0, 2026-12-15 04:38:18–04:50:00 +05 (полные сюиты трёх модулей).

### Изменённые файлы (правка P2)

1. `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncSwitchWindowTest.kt` — тест отмены + ворота
   inspect + `open(withWatcher)`.
2. `remote/server/src/test/kotlin/app/plasmatv/remote/server/RemoteServerTest.kt` — проверка освобождения
   порта вне `catch (BindException)`.
3. `providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveCloudCapTest.kt` —
   `awaitSeedQuiet` вместо ожидания `lastSuccessMs`.