# Отчёт: AUTOPICK-SPEED — замеры скорости для автовыбора (часть 2)

> **Дата:** 2026-12-16
> **Ветка:** `autopick-speed`
> **Основание:** решение владельца 2026-12-16 ([docs/11-decisions.md](../11-decisions.md)), метод [docs/research/autopick-balance-2026-12.md](../research/autopick-balance-2026-12.md) §4.1–4.3 (без ручной настройки скорости).

## Что сделано

1. **Замер сессии поверх существующего владельца статистики (`SessionStats`, A60-3)**
   - [SessionStats.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/SessionStats.kt) расширен необязательными хуками `onSample(TorrentStats, Long)` и `onStop()` (вызывается не более одного раза даже при повторном `stop()` или отмене `scope`). Второй опрос движка не создаётся; работает одинаково для встроенного движка (`WORKING`) и внешнего TorrServer (`PRELOADING` / `WORKING`).
   - [SessionSpeedSampler.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/SessionSpeedSampler.kt) принимает сэмплы `downloadSpeedBytesPerSecond` только в активной фазе (`PRELOADING` / `WORKING`, `speed >= 64_000 Б/с` ≈ 0,512 Мбит/с — отсекает паузу, полный кеш и фоновый служебный трафик) и на здоровом рое (`connectedSeeders >= 10` или `activePeers >= 10`).
   - Сэмплы агрегируются средним в 5-секундных окнах (`WINDOW_MS = 5_000L`), что выравнивает 1 с/2 с опрос на заставке/контролах против 10 с heartbeat при просмотре и сглаживает короткие всплески кеша. Итог сессии — линейно интерполированный `p85` по окнам.
   - Порог засчёта сессии: **`MIN_SESSION_WINDOWS = 6`** (~30 с при активном 1–2 с опросе или ~50–60 с при 10 с heartbeat). Обоснование: отсекает короткие превью и стартовый разгон TCP/uTP, а при `>= 6` окнах `p85` уже отрезает 75 % одиночного верхнего выброса. Верхняя граница памяти на сессию — `MAX_SESSION_WINDOWS = 720`.
   - При смене типа сети (`Wi-Fi` ↔ `Ethernet`) посреди сессии накопленные окна сбрасываются, чтобы не смешивать типы сети.
   - [TorrentSelection.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/files/TorrentSelection.kt) подключает `SessionSpeedSampler` внутри `maintain(...)` и передаёт завершённый итог в `onSessionSpeed`.

2. **Сводка, медиана по типу сети и `V_link_cap`**
   - [NetworkSpeed.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/NetworkSpeed.kt): `NetworkSpeedSummary` хранит ограниченное кольцо последних **`N = 10`** итогов сессий (`SpeedSample(mbps, network)`), а не растущий журнал.
   - **Обоснование `N = 10`:** при 2–3 просмотрах в неделю это 3–5 недель истории; медиана по 10 значениям устойчива к 4 вечерним просадкам провайдера/роя, но адаптируется за 5–6 просмотров после смены тарифа или роутера. Увеличение `N` (30–50) замедлило бы адаптацию на месяцы без выигрыша в стабильности медианы; уменьшение (`3–5`) сделало бы оценку чувствительной к двум подряд слабым вечерам. `N = 10` оптимально.
   - `V_measured` = медиана записей для текущего `NetworkKind` (`WIFI` / `ETHERNET`; SSID не читается, дополнительных разрешений не требуется) при `>= 2` записях этого типа сети.
   - `V_link_cap` = `NetworkCapabilities.getLinkDownstreamBandwidthKbps() / 1000.0` × `0,5` (Wi-Fi) или × `0,85` (Ethernet).
   - `V_user = min(V_measured, V_link_cap)`, при холодном старте (`< 2` сессий) — `min(AutoPick.DEFAULT_USER_SPEED_MBPS, V_link_cap)` (60 Мбит/с с ограничителем канала).

3. **Хранение и синхронизация (`:core:sync`)**
   - [Protocol.kt](../../core/sync/src/main/kotlin/app/plasmatv/core/sync/Protocol.kt): в `SharedSchema` добавлена секция `device-speed` (`DEVICE_SPEED_SECTION`): разрешены `put` и `delete` с пустыми `field`/`source` и строгой валидацией `entity` по `^[0-9a-f]{32}$`; `clear` запрещён, чтобы один ТВ не мог стереть сводки остальных.
   - `DeviceSpeedFingerprint`: стабильный отпечаток ТВ — первые 128 бит (32 строчных hex-символа) SHA-256 от `v1\0<manufacturer>\0<model>\0<Settings.Global.DEVICE_NAME>` (в нижнем регистре с `trim`). Открытое имя устройства, модель, SSID и персональные данные не попадают ни в ключ, ни в JSON `{v: 1, samples: [{mbps, net}]}`.
   - `NetworkSpeedStore` читает и обновляет только регистр своего отпечатка через `SharedData` / `SyncCore` (запись идёт на `appScope` + `Dispatchers.IO`, поэтому закрытие экрана и `viewModelScope.cancel()` не обрывают сохранение; Room-миграция не нужна — регистр хранится в `sync_state_chunks` и автоматически попадает в `RecoveryCopy`).
   - После сброса ТВ (новый `deviceId`) и восстановления синхронизации ТВ вычисляет тот же отпечаток и подхватывает свою сводку. Чужие сводки другие ТВ игнорируют.
   - Совместимость со старыми сборками: по контракту «неизвестные события» старая сборка держит события `device-speed` в `pending` (как пакетные, так и B2 `CloudRegister`), не блокируя остальные разделы, и применяет их через `replayUnknown()` после обновления; при полной замене снимком с неизвестным регистром в `records` возвращает `UPDATE_REQUIRED`.

4. **Единая точка доступа для всех вызовов `AutoPick`**
   - [AppContainer.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt) владеет `networkSpeed: NetworkSpeedStore`.
   - Все 3 места вызова `AutoPick.choose` / `AutoPick.rankForSelection` ([WatchPick.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/WatchPick.kt), [SourcesScreen.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt), [PlaybackLibrary.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackLibrary.kt)) получают `measuredSpeedMbps` из одной точки `container.networkSpeed.effectiveSpeedMbps()` через `SourcesViewModel.measuredSpeedMbps()` и `autoPickContext(...)`.

5. **Документация**
   - [docs/22-sync-contract.md](../22-sync-contract.md): добавлена строка `device-speed` в реестр данных v1.
   - [docs/14-sync.md](../14-sync.md): добавлена строка в таблицу «Состав и области данных».
   - [docs/design/18-design-system.md](../design/18-design-system.md): уточнена строка об источнике скорости в разделе 8.10.

## Что проверено и чем

Дата всех прогонов: **2026-12-16**.

1. **Юнит-тесты и lint (`:core:sync:test`, `:app-tv:testDebugUnitTest`, `:app-tv:lintDebug`)**
   - Команда: `./gradlew :core:sync:test :app-tv:testDebugUnitTest :app-tv:lintDebug`
   - Результат: **exit 0**, `BUILD SUCCESSFUL in 19s` (финальный прогон после добавления всех тестов и `NetworkSpeedProbe`).
   - Покрытие новых тестов:
     - [DeviceSpeedSyncTest.kt](../../core/sync/src/test/kotlin/app/plasmatv/core/sync/DeviceSpeedSyncTest.kt): валидация схемы (`put`/`delete`, запрет `clear` и открытых имён), LWW merge по `(timeMs, deviceId)` и изоляция разных ТВ, удержание `device-speed` в `pending` на старом клиенте и применение через `replayUnknown()` (пакеты + B2 `CloudRegister`), `UPDATE_REQUIRED` на старом клиенте при замене снимком, восстановление сводки после «сброса» (новый `deviceId` с тем же отпечатком).
     - [SessionSpeedSamplerTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/SessionSpeedSamplerTest.kt): расчёт `p85` по 5 с окнам, порог `MIN_SESSION_WINDOWS = 6`, отсев нездорового роя (`9/9`) и приём на границе `10/0` и `0/10`, отсев неактивных состояний и скоростей `< 64_000 Б/с`, сброс при смене сети, идемпотентность `finish()`, интеграция с `TorrentSelection` и единственным циклом опроса `SessionStats`.
     - [NetworkSpeedTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/data/NetworkSpeedTest.kt): кольцо `N = 10`, медиана по типу сети (≥ 2 сессий), `V_link_cap` (×0,5 Wi-Fi / ×0,85 Ethernet) и холодный старт `min(60, V_link_cap)`, стабильность и отсутствие открытого текста в отпечатке, устойчивый JSON-разбор будущих/битых записей, `NetworkSpeedStore` с `SyncCore` (игнор чужого ТВ + восстановление после сброса), передача `measuredSpeedMbps` в `WatchPickSearch` → `AutoPick.choose`.

2. **Мутационная проверка ключевых условий (5/5 мутантов убито)**
   - `M1_swarm_or_to_and` (`||` → `&&` в `isQualifyingSample`): **KILLED** (exit 1)
   - `M2_min_windows_boundary` (`< minWindows` → `<= minWindows`): **KILLED** (exit 1)
   - `M3_median_min_sessions` (`< MIN_SESSIONS_FOR_MEASURED` → `< 1`): **KILLED** (exit 1)
   - `M4_link_cap_min_to_max` (`minOf(base, cap)` → `maxOf(base, cap)`): **KILLED** (exit 1)
   - `M5_schema_allow_clear` (снятие запрета `action != "clear"` в `SharedSchema`): **KILLED** (exit 1)
   - Время прогона 5 мутаций: `18s`. Все мутации откачены.

3. **Эмулятор `tv34` (`emulator-5554`, headless; физический ТВ `<адрес ТВ>:5555` не трогался)**
   - Команда сборки: `./gradlew :app-tv:assembleDebug` → **exit 0**, `BUILD SUCCESSFUL in 15s`.
   - Команда прогона пробы: `./gradlew :app-tv:assembleDebugAndroidTest && adb -s emulator-5554 install -r app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk && adb -s emulator-5554 logcat -c && adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.NetworkSpeedProbe && adb -s emulator-5554 logcat -d -s NetworkSpeed`
   - Результат: **exit 0**, `INSTRUMENTATION_CODE: -1` (`RESULT_OK`), время `4s` сборка + прогон:
     - `embeddedEngine=0.1.9-plasma.1` (проба реального сервиса встроенного движка)
     - `fingerprintLen=32`, `networkKind=ethernet`, `linkDownstreamKbps=100000` (реальный `ConnectivityManager`)
     - `samplesBefore=1` (пережило перезапуск процесса в Room), `samplesAfter=3`, `effectiveSpeedMbps=47.0`, `syncRegisterSection=device-speed`
     - Лог `NetworkSpeed` (без токенов и персональных данных):
       - `12-16 02:07:22.266  3763  3832 I NetworkSpeed: Recorded session speed: 47.0 Mbps (ethernet, 6 windows, total=2)`
       - `12-16 02:07:22.658  3763  3840 I NetworkSpeed: Recorded session speed: 47.0 Mbps (ethernet, 6 windows, total=3)`
   - После проверки эмулятор остановлен (`adb -s emulator-5554 emu kill`).

## Что НЕ проверено

- Живой многоминутный просмотр реальной публичной раздачи на физическом ТВ (Google TV, 4K HDR) с реальным Wi-Fi 2,4/5 ГГц и внешним TorrServer — **→ A02, не проверено**.
- Сквозной обмен `device-speed` через живые облачные провайдеры (Google Drive / OneDrive / Яндекс Диск / Plasma Sync) на двух физических ТВ (покрыто юнит-тестами `SyncCore` и B2 `CloudRegisterPort`) — **→ A02, не проверено**.

## Версии инструментов и зависимостей

- Gradle: `9.9.1`, JDK 21
- Встроенный движок (`nuvio-engine`): `v0.1.9-plasma.1` (из `gradle/engine.properties`)
- Android Emulator: `37.2.13.0`, AVD `tv34` (Android 14 / API 34, `x86`)
- Новые внешние зависимости не добавлялись.

## Риски и оставшиеся вопросы

- **Два одинаковых ТВ с одинаковым `Settings.Global.DEVICE_NAME`** дают один отпечаток и делят сводку скорости. Постановка задачи допускает это поведение; если один из ТВ стоит на Wi-Fi, а другой на Ethernet, `NetworkKind` разделяет их расчёт `V_measured`, но оба пишут в одно кольцо `N = 10`.
- **Изменение имени ТВ пользователем в настройках Android** после сброса меняет отпечаток — ТВ начнёт собирать новую сводку с холодного старта (`60 Мбит/с` с ограничителем `V_link_cap`), старый регистр в облаке останется безобидным (~300 Б).
- **Миграция и отмена:** Room-миграции не требуются (`device-speed` хранится в существующем `sync_state_chunks` и резервируется в `RecoveryCopy`); запись при завершении сессии выполняется на `appScope` + `Dispatchers.IO` с `Mutex`, поэтому закрытие экрана не отменяет сохранение и не допускает потери сэмпла при гонке.
- **Приватность:** в ключе регистра — только 128-битный SHA-256 хеш; в значении — только `{v, samples: [{mbps, net}]}`; в логах — только число Мбит/с, тип сети и счётчики окон/сэмплов.

## Изменённые файлы

- `core/sync/src/main/kotlin/app/plasmatv/core/sync/Protocol.kt`
- `core/sync/src/test/kotlin/app/plasmatv/core/sync/DeviceSpeedSyncTest.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/SessionSpeedSampler.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/SessionStats.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/NetworkSpeed.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/files/TorrentSelection.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/WatchPick.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackLibrary.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/playback/SessionSpeedSamplerTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/NetworkSpeedTest.kt`
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/NetworkSpeedProbe.kt`
- `app-tv/src/androidTest/AndroidManifest.xml`
- `docs/22-sync-contract.md`
- `docs/14-sync.md`
- `docs/design/18-design-system.md`
- `docs/reviews/AUTOPICK-SPEED.md`
