# Отчёт: PLAYER-RESILIENCE — устойчивость плеера по находкам TorrStream v1.1.43–v1.1.45

> **Дата:** 2026-12-15
> **Ветка:** `player-resil`
> **Основание:** одобрение владельца 2026-12-15; разбор [docs/research/torrstream-releases-2026-12.md](../research/torrstream-releases-2026-12.md) (§2.3, §2.4, §2.7, §2.8). Код TorrStream (GPL-3.0) не копировался; идеи реализованы самостоятельно в архитектуре Plasma TV.

## 1. Что сделано

### 1.1. Буфер и таймауты ExoPlayer (§2.3)

- **[PlayerLoadControl.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlayerLoadControl.kt):**
  - Единый подкласс `PlasmaLoadControl` поверх `DefaultLoadControl` (объединяет основной плеер и `staging`-кандидат без дублирования).
  - Добавлен управляемый выход за байтовый лимит `targetBufferBytes` при угрозе дедлока «буфер полон, играть нечего» (`shouldOverflowForDeadlock`): когда `bufferedDurationUs < DEADLOCK_BUFFER_FLOOR_US` (`1_000_000L`, 1 с), разрешена догрузка сверх `targetBufferBytes`, но не более чем на `+DEADLOCK_OVERFLOW_MAX_BYTES` (`64 MiB`) и только пока запас Java heap `> DEADLOCK_HEAP_HEADROOM_BYTES` (`48 MiB`). Все константы именованные и прокомментированы.
  - **Решение по `bufferForPlaybackMs`:** в Media3 `1.11.1` `DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS` уже равен `1_000` мс (и `DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS` = `2_000` мс), что совпадает с дефолтами `PlayerBuffer(startSec = 1, rebufferSec = 2)` в [PlayerBuffer.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/PlayerBuffer.kt). Поэтому при `buffer.custom == false` переопределять порог старта не требуется и конфликта с пользовательской настройкой «Свой буфер» нет; при `buffer.custom == true` по-прежнему применяется `buffer.startSec * 1000`.
- **[PlaybackController.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt):**
  - В `ExoPlayer.Builder` отключены ложные stuck-таймауты для медленных торрентов: `setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)` и `setStuckPlayingNotEndingTimeoutMs(Int.MAX_VALUE)`.
  - Проверен `detachSurfaceTimeoutMs`: ранее не задавался (дефолт Media3 — `2_000` мс). Задан `DETACH_SURFACE_TIMEOUT_MS = 5_000L` (5 с) с комментарием — даёт медленным ТВ-декодерам (Amlogic/Tegra) время освободить `Surface` при сворачивании/переключении.

### 1.2. Повторы, пересборка, `StuckPlayerException` и отмена (§2.4)

- **[PlaybackFailure.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt)** и **[PlaybackController.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt):**
  - **Граница со `StreamLoadPolicy`:** [StreamLoadPolicy.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/StreamLoadPolicy.kt) (`MAX_RETRIES = 10`, задержка 1..6 с, ~40 с) остаётся единственным механизмом сетевых/HTTP-5xx/408/429 повторов на уровне загрузчика Media3. Он намеренно возвращает `C.TIME_UNSET` (не повторяет) для клиентских 4xx (включая `416`), `ParserException` (`ERROR_CODE_PARSING_CONTAINER_*`), `ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE` и `Loader.UnexpectedLoaderException`. Эти ошибки сразу попадают в `PlaybackController.onError`, где и перехватываются новым `PlaybackRecovery` — пересечения со `StreamLoadPolicy` нет. Постоянные 404/403/410 не повторяются ни там, ни там.
  - **До первого кадра (`!started`):** `isStartupRetryableError` распознаёт `ERROR_CODE_PARSING_CONTAINER_MALFORMED`, `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED`, `ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE`, HTTP `416` (`httpStatusOf(error) == 416`) и `Loader.UnexpectedLoaderException`. `PlaybackRecovery` разрешает до `MAX_STARTUP_RETRIES = 3` повторов с растущей паузой `2 с * attempt` (2 с, 4 с, 6 с); на 4-й ошибке повторы прекращаются и пользователю показывается обычная `PlaybackFailure` (постоянная ошибка отсутствующего файла не зацикливается).
  - **После первого кадра (`started`):** `isMidPlaybackRestartableError` распознаёт сбой уровня плеера (`rendererFormat == null` с `ERROR_CODE_FAILED_RUNTIME_CHECK` или `ERROR_CODE_UNSPECIFIED`) и разовый сбой аппаратного 4K-декодера (`isVideoDecoderFailure` на `> 1920×1088` не в `FfmpegVideoRenderer`). Выполняется 1 пересборка плеера в ту же позицию (`MAX_MID_PLAYBACK_RESTARTS = 1`, встроено в существующий `restartAfterFallback`); после `onRenderedFirstFrame()` и > 60 с воспроизведения (`RESTART_HELPED_MS = 60_000L`) счётчик сбрасывается.
  - **`StuckPlayerException`:** `isStuckPlayerError` проверяет цепочку причин; `isVideoDecoderFailure` и `isMidPlaybackRestartableError` явно исключают `StuckPlayerException`, поэтому зависание плеера никогда не классифицируется как ошибка видеодекодера.
  - **Отмена:** `restartAfterFallback(delayMs)` планирует паузу и пересоздание плеера через `PlaybackRecovery.schedule(scope, delayMs)` в корутине сессии контроллера. `stop()`, `close()` (выход из плеера, смена серии или раздачи в `PlaybackSession`) и `retry()` вызывают `recovery.cancelPending()` / `scope.cancel()`, а внутри колбэка дополнительно проверяется `foreground && !closed`.

### 1.3. Запрет программного отката для 4K и сообщение о неподдерживаемом 4K (§2.7)

- **[PlaybackRenderers.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackRenderers.kt):** `softwareVideoRendererAccepts` отклоняет `isAboveFullHd(format)` (`width > 1920 || height > 1088`), поэтому программный `FfmpegVideoRenderer` не принимает 4K ни в одном режиме.
- **[PlaybackFailure.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt):**
  - `videoFallbackDecoder` для 4K (`isAboveFullHd(format)`) не разрешает откат ни на `FfmpegVideoRenderer`, ни на программный `MediaCodec` — допускается только другой аппаратный декодер.
  - После фактического отказа видеодекодера на 4K `is4kUnsupportedOnHardware` проверяет `MediaCodecInfo.hardwareAccelerated && isVideoSizeAndRateSupported(width, height, rate)`. Если аппаратные декодеры не поддерживают размер/частоту кадров, `playbackFailure(..., unsupported4k = true)` формирует понятное сообщение с действием `PlaybackErrorAction.SOURCES`.
  - Ресурсы локализации добавлены в [values/strings_player.xml](../../app-tv/src/main/res/values/strings_player.xml) (`ru`) и [values-en/strings_player.xml](../../app-tv/src/main/res/values-en/strings_player.xml) (`en`): `player_err_title_4k_unsupported`, `player_err_msg_4k_unsupported`, `player_recovery_reopening`, `player_recovery_restarting`. Ошибки плеера идут через существующий механизм `PlaybackFailure` + `UiText`/`ProfileText` (а не дублируют `UserMessages.kt`, который обслуживает исключения каталога/поиска/движка).

### 1.4. Селектор MPEG-4 (§2.8)

- **[PlaybackRenderers.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackRenderers.kt):** `filterVideoDecoders` в `MediaCodecSelector` для `video/mp4v-es` (`MimeTypes.VIDEO_MP4V`) пропускает только декодеры с `hardwareAccelerated == true` (с сохранением фильтрации `excludedVideoDecoders`), отсекая системный программный MPEG-4 декодер Android.

## 2. Что проверено и чем

### 2.1. Юнит-тесты и lint (JVM)

- **Команда:** `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug`
- **Дата:** 2026-12-15 · **Код выхода:** `0` · **Время:** `1m 22s`
- **Новые и расширенные тесты:**
  - [PlayerLoadControlTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlayerLoadControlTest.kt): превышение `targetBufferBytes` при `bufferedDurationUs < 1 с` и достаточном heap; запрет превышения при `bufferedDurationUs >= 1 с`; отказ при heap `<= 48 MiB`; потолок `+64 MiB`.
  - [PlayerResilienceTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlayerResilienceTest.kt): 3 повтора стартового мусора (2 с / 4 с / 6 с) и отказ на 4-й попытке; `IO_READ_POSITION_OUT_OF_RANGE` и отсутствие повтора на `404`; 1 пересборка после первого кадра и сброс счётчика через `> 60 с` виртуального времени (`runTest` / `advanceTimeBy`); пересборка аппаратного 4K только после первого кадра; отмена отложенного повтора через `cancelPending()` и через отмену `CoroutineScope`; исключение `StuckPlayerException` из ошибок видеодекодера; запрет программного отката 4K; диагностика неподдерживаемого 4K и `PlaybackErrorAction.SOURCES`; фильтрация системного программного MPEG-4 в `MediaCodecSelector`.

### 2.2. Мутационная проверка ключевых условий

Каждая мутация вносилась точечно, прогонялся целевой класс тестов (`./gradlew :app-tv:testDebugUnitTest --tests ...`), фиксировался красный результат (`exit=1`), после чего исходный код восстанавливался:

| Мутация | Сломанное условие | Код выхода | Упавший тест |
| --- | --- | --- | --- |
| M1 | `heapHeadroomBytes > DEADLOCK_HEAP_HEADROOM_BYTES` → `true` | `1` | `PlayerLoadControlTest > allows overflow above target bytes when buffered duration is below 1 s and heap headroom is sufficient` |
| M2 | `startupRetries < MAX_STARTUP_RETRIES` → `<=` | `1` | `PlayerResilienceTest > startup garbage retries up to 3 times with growing delay then stops` |
| M3 | `clockMs() - since > RESTART_HELPED_MS` → `>=` | `1` | `PlayerResilienceTest > mid-playback restart fires once and resets after more than 60 s of virtual time` |
| M4 | `!isStuckPlayerError(error) &&` → `true &&` | `1` | `PlayerResilienceTest > StuckPlayerException is not treated as video decoder failure or mid-playback restart` |
| M5 | `(!aboveFullHd && softwareSupports(mime))` → `softwareSupports(mime)` | `1` | `PlayerResilienceTest > 4K does not fall back to software FFmpeg or software MediaCodec` |
| M6 | `val softwareMpeg4 = mime == MimeTypes.VIDEO_MP4V && !info.hardwareAccelerated` → `false` | `1` | `PlayerResilienceTest > MPEG-4 selector keeps only hardware decoders and respects exclusions` |

### 2.3. Эмулятор `tv34` (`emulator-5554`)

Физический ТВ (`<адрес ТВ>:5555`) не затрагивался; все команды `adb` адресованы строго `-s emulator-5554`. Эмулятор запущен и остановлен скриптом проверки, фоновых процессов не оставлено.

- **Сборка APK:** `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` — `exit=0`, `29s`.
- **Проба 1 (`SoftwareVideoProbe` на `bridge-video.mkv` через HTTP reverse `127.0.0.1:18089`):**
  - Команда: `adb -s emulator-5554 shell am instrument -w -e urls http://127.0.0.1:18089/bridge-video.mkv -e seconds 4 app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.SoftwareVideoProbe`
  - Вывод: `bridge-video.mkv: video=c2.goldfish.h264.decoder mime=video/avc codecs=avc1.64000A audio=ffmpegLavc61.19.101-aac rendered=40 dropped=0 maxConsecutiveDropped=0 skipped=0 cpu=39% of one core pos=3905ms | afterSeek pos=94536ms state=3 renderedDelta=45 audioRate=44100 audioOutput=414`
  - Статус: **пройдено** (обычное воспроизведение и перемотка не сломаны).
- **Проба 2 (`PlaybackSwitchProbe` на `bridge-video.mkv` через `PlaybackController` / `PlaybackSession`):**
  - Команда: `adb -s emulator-5554 shell am instrument -w -e url http://127.0.0.1:18089/bridge-video.mkv app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.PlaybackSwitchProbe`
  - Статус: все 8 сценариев воспроизведения и переключения потоков (ручная привязка, перенос позиции и паузы, ближайшая серия, отмена кандидата, ошибка нового потока, быстрые отмены, фокус, отмена Back) **прошли**; на шаге UI-панели `choicePanel` зафиксировано несвязанное падение `IllegalStateException: unfiltered releases tab` (ожидалась вкладка без фильтра автовыбора в тестовой среде). Общее время прогона обеих проб с запуском/остановкой `tv34`: `1m 15s`, код выхода скрипта `0`.

## 3. Что НЕ проверено

- Поведение переполнения буфера (+64 МиБ при запасе heap > 48 МиБ) на реальных 4K HDR ремуксах с 192 MiB Java heap (Google TV, 4K HDR) — **→ A02, не проверено**.
- Реальная работа `detachSurfaceTimeoutMs = 5_000` на аппаратных декодерах Amlogic/Tegra при сворачивании — **→ A02, не проверено**.
- Реальный отказ аппаратного 4K-декодера и `MediaCodecInfo.isVideoSizeAndRateSupported` на HD-телевизоре без 4K — **→ A02, не проверено**.
- Реальный MPEG-4 ASP (XviD/DivX > 1024×576) на физическом ТВ — **→ A02, не проверено**.
- Шаг `choicePanel` (`unfiltered releases tab`) в `PlaybackSwitchProbe` на `tv34` (не относится к изменениям устойчивости плеера).

## 4. Версии инструментов и зависимостей

- Media3 ExoPlayer / UI: `1.11.1`
- nextlib-media3ext: `1.11.1-0.18.0`
- Kotlin: `2.4.21` · AGP: `9.5.1` · kotlinx-coroutines: `1.11.0` · JUnit: `4.13.2`
- Эмулятор: AVD `tv34` (`emulator-5554`)

## 5. Риски и открытые вопросы

- **Память на 192 MiB heap:** при активном доборе `+64 МиБ` суммарный буфер может достигать 128 МиБ в куче, но порог `> 48 МиБ` свободного heap жёстко отсекает добор до приближения к OOM; реальный профиль памяти на 4K-ремуксах подлежит проверке в A02.
- **Открытых вопросов нет.**

## 6. Изменённые файлы

- [app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlayerLoadControl.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlayerLoadControl.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackRenderers.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackRenderers.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt)
- [app-tv/src/main/res/values/strings_player.xml](../../app-tv/src/main/res/values/strings_player.xml)
- [app-tv/src/main/res/values-en/strings_player.xml](../../app-tv/src/main/res/values-en/strings_player.xml)
- [app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlayerLoadControlTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlayerLoadControlTest.kt)
- [app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlayerResilienceTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlayerResilienceTest.kt)
- [docs/reviews/PLAYER-RESILIENCE.md](PLAYER-RESILIENCE.md)
