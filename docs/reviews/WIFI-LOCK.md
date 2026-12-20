# 211 · WIFI-LOCK — Wi-Fi не засыпает во время торрент-воспроизведения

> 2026-12-20 · Plasma TV 1.1.2, база `4c7901d1` · эмулятор `tv34`, API 34, x86 · исправлено по ревью-файдингу: режим лока `WIFI_MODE_FULL_HIGH_PERF` вместо `WIFI_MODE_FULL_LOW_LATENCY`

## Результат

Плеер получает Media3 `setWakeMode(C.WAKE_MODE_NETWORK)` — встроенные WakeLock и Wi-Fi-блокировку Media3 во время воспроизведения, без второго лока. Сервис встроенного движка держит одну несчётную `WifiManager.WifiLock` (`WIFI_MODE_FULL_HIGH_PERF` — режим из байткода Media3 1.11.1; на API 34+ платформа сама заменяет его на low latency) с первой открытой сессии — включая подготовку до старта плеера — до закрытия последней сессии или уничтожения сервиса. `WAKE_LOCK` появился в слитом манифесте приложения. Десять юнит-тестов и шесть мутаций; пробы на `tv34` показали захват, удержание и освобождение блокировки в `dumpsys wifi`.

## 1. Что сделано (по пунктам приёмки)

1. **Плеер — Media3, без второго лока.** Выполнено. [PlaybackController.kt:407](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt#L407) — `.setWakeMode(C.WAKE_MODE_NETWORK)` в цепочке `ExoPlayer.Builder`. Media3 1.11.1 (`ExoPlayerImpl`, байткод AAR этого проекта): `wifiLockManager.setEnabled(wakeMode == 2)`; `WifiLockManagerInternal` создаёт `createWifiLock(3, …)` — 3 = `WIFI_MODE_FULL_HIGH_PERF` (значения констант проверены по `android.jar` API 37: FULL=1, SCAN_ONLY=2, HIGH_PERF=3, LOW_LATENCY=4), `setReferenceCounted(false)`, проверяет `WAKE_LOCK` и null-`WifiManager`. Свидетельство: компиляция и lint, exit 0 (п. 2).
2. **Сервис — одна несчётная блокировка на время активных сессий.** Выполнено. [EmbeddedWifiLock.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedWifiLock.kt) — интерфейс `EmbeddedWifiLock` и `SystemEmbeddedWifiLock` режим `WIFI_MODE_FULL_HIGH_PERF` как в байткоде Media3, с локальным `@Suppress("DEPRECATION")`; KDoc с проверенными фактами по API 12/29/34 и ссылками на Android-доки; путь создания лока (`createWifiLock`) инъектируется для юнит-теста. [EmbeddedServiceSessions.kt:34](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessions.kt#L34) — `acquire()` при создании движка (первая сессия, до подготовки); [:70](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessions.kt#L70) — `release()` в `shutdown()` (последняя сессия/сбой запуска); [:61](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessions.kt#L61) — `release()` в `destroy()`. [EmbeddedEngineService.kt:35–36](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineService.kt#L35) — блокировка создаётся в `onCreate` (контекст сервиса не привязан в конструкторе) и передаётся сессиям. Свидетельство: юнит-тесты (п. 4) и проба на эмуляторе (п. 2).
3. **Манифест — только WAKE_LOCK.** Выполнено. [app-tv/AndroidManifest.xml:9](../../app-tv/src/main/AndroidManifest.xml#L9), [engine/embedded/AndroidManifest.xml:3](../../engine/embedded/src/main/AndroidManifest.xml#L3) (прецедент `INTERNET` в обоих модулях). Слитый манифест: `app-tv/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml` содержит `WAKE_LOCK` (9 `uses-permission` всего). Других новых прав нет.
4. **Юнит-тесты.** Выполнено: [EmbeddedServiceSessionsTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessionsTest.kt) — захват на первой сессии, одна блокировка на несколько сессий, нет освобождения на первом закрытии, освобождение на последнем; [EmbeddedWifiLockTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedWifiLockTest.kt) — нет падения при недоступном `WifiManager`, без права `WAKE_LOCK`, режим в `createWifiLock` = `WIFI_MODE_FULL_HIGH_PERF` и проверка права до создания лока. 10 тестов, 0 падений.
5. **Документы — одна точка в 06-torrents.** Выполнено. [06-torrents.md:21](../../docs/06-torrents.md#L21) — один пункт в секции встроенного движка; раздел не переписан. `check-links.py`, exit 0.

## 2. Прогоны (2026-12-20)

- `./gradlew :engine:embedded:test :app-tv:testDebugUnitTest :app-tv:assembleDebug :app-tv:lintDebug` — exit 0, 3 м 17 с, `BUILD SUCCESSFUL in 3m 17s`, 181 задач (108 выполнены, 53 из кеша, 20 актуальны).
- `./gradlew :app-tv:assembleDebugAndroidTest` — exit 0, 13 с (обязателен при изменениях `app-tv`; компиляция `androidTest` не входит в `test`).
- `./gradlew test` — exit 0, 11 с; сохранённые XML: 2124 тестов (2119 от задачи 210 + 5 новых), 0 failures/errors, 5 skipped.
- `./gradlew :engine:embedded:test` — exit 0, 1 м 11 с (первый полный прогон с новыми тестами); адресный `--tests` не работает в этой сборке (`Unknown command-line option '--tests'`, Gradle 9.9.1 + configuration cache), прогонялся целиком модуль.
- `python3 tools/check-privacy.py` — exit 0, `privacy: 0 hits`.
- `python3 docs/agents/check-links.py docs/06-torrents.md docs/reviews/WIFI-LOCK.md` — exit 0.
- **Повторный прогон после ревью-фикса (2026-12-20):** `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug :app-tv:assembleDebug` — exit 0, 1 м 33 с; `./gradlew :engine:embedded:test` — exit 0 (10 тестов модуля: 6 сессий + 4 лока); `./gradlew :app-tv:assembleDebugAndroidTest` — exit 0, 5 с; `python3 tools/check-privacy.py` — 0 хитов.
- **Эмулятор `tv34`** (`emulator-5578`, x86, API 34). Предыдущий экземпляр AVD уже был остановлен до начала работы; свой экземпляр запущен командой из [bench/README](../../engine/embedded/bench/README.md) и остановлен после задачи (`adb emu kill` → OK). Физический ТВ (подключён по сетевому ADB) не тронут. Фикстура `seed.py` (2 450 331 191 байт, 2337 кусков, `--lan-ip 192.168.0.122`), проба `BALANCED/256`, `BENCH_SECONDS=45`: `bench=ok`, `INSTRUMENTATION_CODE: -1`, `adb_exit=0 bench_exit=0 elapsed_ms=49569`; `samples.csv`: `create storage=Memory … profile=Balanced`, `open_ms=999`, дальний/начальный Range 3/9 мс до первого байта. (Первая проба — бинарник до ревью-фикса, режим 4.)
  - `dumpsys wifi` во время воспроизведения: `Locks acquired: 0 full high perf, 1 full low latency`; `Locks released: 0 full high perf, 0 full low latency`; `Locks held: WifiLock{PlasmaEngine:WifiLock type=4 uid=1000 workSource=WorkSource{10122}}`.
  - `dumpsys wifi` после закрытия сессии: `Locks released: 0 full high perf, 1 full low latency`; `Locks held:` пусто — освобождение на закрытии подтверждено.
  - `dumpsys power` после пробы: `Wake Locks: size=0` — проба использует собственный плеер без `setWakeMode`, сервис держит только `WifiLock`; плеерный лока проверяется кодом (п. 1), не пробой.
  - **Вторая проба после ревью-фикса (бинарник с режимом 3):** тот же harness, `bench=ok`, `adb_exit=0 bench_exit=0 elapsed_ms=50421`, `open_ms=1268`. `dumpsys wifi` во время воспроизведения: `Locks acquired: 0 full high perf, 1 full low latency`, `Locks held: WifiLock{PlasmaEngine:WifiLock type=4 …}` — код передаёт режим 3 (HIGH_PERF), платформа API 34 сама заменяет его на 4 (LOW_LATENCY), как документировано; после закрытия сессии `1 full low latency` released, `Locks held:` пусто.
  - Ограничение: эмулятор работает на виртуальном Ethernet ([EMBEDDED-BUFFERING, §1](EMBEDDED-BUFFERING.md)); `dumpsys wifi` показывает реестр блокировок, а не энергосбережение реального радио.

## 3. Мутации (все пойманы)

| Мутация | Результат |
| --- | --- |
| Убрать `wifiLock.acquire()` в `open()` | 3 теста упали (первая сессия, destroy, сбой запуска) |
| `release()` на каждом `close()`, не только на последнем | `wifiLockHeldFromFirstSessionUntilLastClose` упал |
| Убрать `release()` в `destroy()` | `wifiLockReleasedOnServiceDestroyWithActiveSessions` упал |
| Убрать `release()` в `shutdown()` | 2 теста упали (последнее закрытие, сбой запуска) |
| Null-страж `?: return` → `!!` в `acquire()` | `acquireAndReleaseWithoutWifiManagerDoNotCrash` упал |
| `WIFI_LOCK_MODE`: HIGH_PERF → LOW_LATENCY (ревью-фикс) | `createWifiLockReceivesHighPerfMode` упал |

Проверка права `WAKE_LOCK` до создания лока покрыта юнит-тестом (`createWifiLockIsNotCalledWithoutPermission`). Не проверяемо на JVM (нужен настоящий `WifiManager`): `setReferenceCounted(false)`, `isHeld`-страж в `release()`. Режим подтверждён байткод-паритетом с Media3 1.11.1 (`iconst_3` = HIGH_PERF по `android.jar` API 37), юнит-тестом и пробой на эмуляторе (тег `PlasmaEngine:WifiLock`, счётчик `full low latency` после платформенного отображения режима 3 → 4 на API 34).

## 4. Визуальная проверка

Не применима: экраны и дизайн-система не менялись.

## 5. Что НЕ проверено

- Энергосбережение реального Wi-Fi-радио на физическом ТВ → A02, не проверено.
- Риск API 28 закрыт ревью-файдингом: исходный код передавал режим 4 (`WIFI_MODE_FULL_LOW_LATENCY`, добавлен в API 29 — на API 28 не существует); исправлено на режим 3 (`WIFI_MODE_FULL_HIGH_PERF`, с API 12 — работает на всём диапазоне minSdk 28; на API 34+ платформа сама заменяет его на low latency).
- Плеерный лока (`setWakeMode`) на устройстве: код компилируется и проходит lint; на `tv34` проба его не использует (см. п. 2).
- Ограничения low-latency на API 34 (активна только при подключении к точке доступа, включённом экране и приложении в переднем плане) — документированы, на ТВ не измерены.

## 6. Риски и вопросы

- Решение владельца 2026-12-20 («Wi-Fi не засыпает при подготовке/воспроизведении») в [11-decisions.md](../11-decisions.md) не записано — запись на координаторе (его зона ответственности, по его указанию не добавлялась); в 06-torrents.md оно названо текстом без якоря.
- Вне объёма, одной строкой: `EmbeddedEngineService.onDestroy` не снимает foreground-уведомление (прежнее поведение; уничтожение сервиса снимает его само) — не менялся.

## 7. Версии и изменённые файлы

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Media3 1.11.1, AAR v0.1.9-plasma.1 (`25eb1196`, SHA-256 в [gradle/engine.properties](../../gradle/engine.properties)), Emulator 37.2.13, adb 37.0.1, FFmpeg/libtorrent для фикстуры `seed.py`.

Изменены: [PlaybackController.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt), [app-tv/AndroidManifest.xml](../../app-tv/src/main/AndroidManifest.xml), [EmbeddedWifiLock.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedWifiLock.kt) (новый), [EmbeddedServiceSessions.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessions.kt), [EmbeddedEngineService.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineService.kt), [engine/embedded/AndroidManifest.xml](../../engine/embedded/src/main/AndroidManifest.xml), [EmbeddedServiceSessionsTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessionsTest.kt), [EmbeddedWifiLockTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedWifiLockTest.kt) (новый), [06-torrents.md](../06-torrents.md), этот отчёт.