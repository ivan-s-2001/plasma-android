# EMBEDDED-STATS-V2 — сиды, пиры и скорость встроенного движка в плеере

> **Дата:** 2026-12-15
> **Ветка:** `emb-stats2`
> **Связанные:** [gradle/engine.properties](../../gradle/engine.properties), [EmbeddedBackend.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedBackend.kt), [EmbeddedEngineService.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineService.kt), [EmbeddedTorrentEngine.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedTorrentEngine.kt)

## Что сделано

1. **Обновлён пин AAR встроенного движка и документация версии:**
   - [gradle/engine.properties](../../gradle/engine.properties): `version=0.1.9-plasma.1`, `sha256=ac5712879d862c82984409814daeaa0324987c0125858e14b88fc8bbda6ea9a8`, обновлён комментарий.
   - Точечно обновлены ссылки на `0.1.9-plasma.1` в [AGENTS.md](../../AGENTS.md), [README.md](../../README.md) и [engine/embedded/README.md](../../engine/embedded/README.md) (включая SHA-256, коммит тега `25eb1196bd3a98aa2ffeab31056338eedee40814` и описание статистики).
2. **`EmbeddedBackend.kt`:**
   - `NativeEngine.stats(hash: String, stream: String?)` теперь принимает `infoHash`.
   - `NuvioNative.stats` вызывает `engine.torrentStats(hash)` через `torrentStatsOrNull` (при `NuvioEngineException` со статусом `8` / «not found» возвращает `null` без исключения) и отображает `connectedSeeds -> connectedSeeders`, `connectedPeers -> activePeers`, `knownPeers -> totalPeers`, `downloadRateBytesPerSecond.toDouble() -> downloadSpeedBytesPerSecond`; `preloadedBytes` по-прежнему берётся из `currentStreamStats(stream)`.
   - Удалён устаревший комментарий «Nuvio reports peers/rate globally».
   - `Session.stats()` во время получения метаданных (`!entry.metadata.isCompleted`) запрашивает `native.stats(infoHash.hex, null)` и возвращает пиры, сиды и скорость со состоянием `TorrentState.GETTING_METADATA` и `preloadedBytes = null`.
3. **RPC службы и клиента:**
   - [EmbeddedEngineService.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineService.kt): для операции `"stats"` передаёт в `Bundle` поля `totalPeers`, `activePeers`, `seeders` (`Int`) и `speed` (`Double`) только если они не `null`.
   - [EmbeddedTorrentEngine.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedTorrentEngine.kt): читает `totalPeers`, `activePeers`, `seeders`, `speed` и `preloaded` по `containsKey`, возвращая `null` при отсутствии ключа.
4. **Тесты и пробник:**
   - [EmbeddedBackendTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedBackendTest.kt): добавлены тесты `statsIncludePeersAndSpeedDuringMetadataAndAfterPrepare` и `nuvioStatsMappingAndNotFoundReturnNullWithoutError`.
   - [EmbeddedEngineClientTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineClientTest.kt): добавлен тест `statsPreservesValuesAndNulls`.
   - [EmbeddedServiceSessionsTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessionsTest.kt): добавлен тест `sessionStatsReturnsValuesAndNullsWithoutError`.
   - [EmbeddedEngineProbe.kt](../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/EmbeddedEngineProbe.kt): добавлен режим `-e statsUi true` для проверки отображения статистики в `PlaybackScreen` на эмуляторе.

## Что проверено и чем

- **Загрузка и проверка SHA-256 AAR (`2026-12-15`):**
  - Команда: `./gradlew :resolveEmbeddedEngineAar`
  - Результат: `BUILD SUCCESSFUL in 1m 40s`, код выхода `0`.
- **Юнит-тесты и lint (`2026-12-15`, после финальной правки кода):**
  - Команда: `./gradlew :engine:embedded:test :app-tv:testDebugUnitTest :app-tv:lintDebug`
  - Результат: `BUILD SUCCESSFUL in 25s`, код выхода `0` (`:engine:embedded:test`, `:app-tv:testDebugUnitTest`, `:app-tv:lintDebug`).
- **Сборка APK и androidTest (`2026-12-15`):**
  - Команда: `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest`
  - Результат: `BUILD SUCCESSFUL in 31s`, код выхода `0`.
- **Эмулятор `tv34` (`emulator-5554`, `2026-12-15`):**
  - `EmbeddedEngineProbe` (полный прогон движка с локальной фикстурой `test-fixture.py`): `INSTRUMENTATION_CODE: -1`, `version=0.1.9-plasma.1`, `playback_seek=true`, `seek_back=true`, `range=true`, `memory_only=true`, `cache_released=true`, `a45_drop=true`, `torrent_file=true`.
  - `EmbeddedEngineProbe -e statsUi true`: `INSTRUMENTATION_CODE: -1`, `stats_ui_texts=Буфер 36 с | 0 сидов | 0 пиров`.
  - Скриншот плеера: [player-stats.png](EMBEDDED-STATS-V2/player-stats.png) — в верхней строке HUD отображаются `Буфер 36 с · ↑ 0 сидов · 0 пиров · Встроенный движок · 360p H.264 · AAC 1.0`. Скорость в момент снимка не отображается, т.к. локальная фикстура 10 МБ скачалась быстрее первого опроса UI и скорость упала ниже порога `MIN_SPEED` (`1024.0` Б/с).

## Что НЕ проверено

- Физический ТВ (`<адрес ТВ>:5555` не затрагивался по условию задачи; читаемость с дивана и реальные пиры/скорость в сети → A02, не проверено).
- Отображение ненулевой скорости загрузки (`КБ/с` / `МБ/с`) на экране плеера `tv34` (локальная фикстура 10 МБ полностью загружается быстрее первого опроса HUD; маппинг `downloadRateBytesPerSecond.toDouble()` и передача через RPC проверены юнит-тестами).

## Версии инструментов и зависимостей

- JDK 21, Gradle 9.9.1, Android SDK `android-37.0`, `nuvio-engine` AAR `0.1.9-plasma.1` (SHA-256 `ac5712879d862c82984409814daeaa0324987c0125858e14b88fc8bbda6ea9a8`), эмулятор `tv34` (Android 14 TV, `emulator-5554`).

## Риски и оставшиеся вопросы

- Нет: поведение при «not found» (статус `8`) и во время `GETTING_METADATA` покрыто юнит-тестами, а сквозная передача через Binder `Bundle` подтверждена на `tv34`.

## Изменённые файлы

- [gradle/engine.properties](../../gradle/engine.properties)
- [AGENTS.md](../../AGENTS.md)
- [README.md](../../README.md)
- [engine/embedded/README.md](../../engine/embedded/README.md)
- [engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedBackend.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedBackend.kt)
- [engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineService.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineService.kt)
- [engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedTorrentEngine.kt](../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedTorrentEngine.kt)
- [engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedBackendTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedBackendTest.kt)
- [engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineClientTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineClientTest.kt)
- [engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessionsTest.kt](../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedServiceSessionsTest.kt)
- [app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/EmbeddedEngineProbe.kt](../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/EmbeddedEngineProbe.kt)
- [docs/reviews/EMBEDDED-STATS-V2.md](EMBEDDED-STATS-V2.md)
- [docs/reviews/EMBEDDED-STATS-V2/player-stats.png](EMBEDDED-STATS-V2/player-stats.png)
