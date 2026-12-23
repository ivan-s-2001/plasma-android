# Релизы TorrStream после v1.1.41: разбор изменений и польза для Plasma TV

> **Архив.** Исторический документ от 2026-12-15. Не нормативен: действующие правила — [референс TorrStream](../16-reference-torrstream.md), [качество и проверки](../09-quality.md), [дорожная карта](../10-roadmap.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

Дата исследования: **2026-12-15**. Изучен репозиторий [cash94/TorrStream-Android](https://github.com/cash94/TorrStream-Android): релизы и коммиты от `v1.1.41` (`b7019a9a`) до `v1.1.46` (`e3a772d9`). Код Plasma TV в рамках исследования не менялся.

> Все аппаратные утверждения ниже («работает / не фризит / падает на ТВ X») приводятся **исключительно как заявления авторов TorrStream** по их отчётам о сбоях; для Plasma TV все аппаратные пункты имеют статус **«→ A02, не проверено»**.

## 1. Список релизов после v1.1.41

Проверка `v1.1.41`: тег [v1.1.41](https://github.com/cash94/TorrStream-Android/releases/tag/v1.1.41) (2026-11-23) указывает ровно на commit [`b7019a9a`](https://github.com/cash94/TorrStream-Android/commit/b7019a9a131de842bb8df1c43075f07f075e29c1), уже изученный и частично интегрированный в Plasma TV ([16-reference-torrstream.md](../16-reference-torrstream.md#интеграция-совместимости-из-v1141)). Правок в `v1.1.41` после `b7019a9a` не было. Уже взятое из `v1.1.41` ниже не повторяется; отмечаются только изменения в этих компонентах после `v1.1.41`.

В каждом из проверенных коммитов (`b7019a9a`, `9a883107`, `b82283e9`, `fec0e075`, `2143bbdd`, `29a4d843`, `e3a772d9`) файл `LICENSE` в корне репозитория — **GNU General Public License v3.0 (GPL-3.0)**.

| Версия / тег | Дата (UTC) | Commit | Сравнение с предыдущим | Краткие заметки к релизу |
| --- | --- | --- | --- | --- |
| `v1.1.42` | 2026-11-25 | [`9a883107`](https://github.com/cash94/TorrStream-Android/commit/9a8831071b97546557669dbb7ab50f7af9bd5e8a) | [v1.1.41…v1.1.42](https://github.com/cash94/TorrStream-Android/compare/v1.1.41...v1.1.42) | Выход двойным нажатием «Назад» на главной: единый выбор из трёх режимов (выключен / удержание / двойное нажатие), перенос «Меню приложения» в «Прочее». |
| `v1.1.43` | 2026-12-08 | [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057) | [v1.1.42…v1.1.43](https://github.com/cash94/TorrStream-Android/compare/v1.1.42...v1.1.43) | Крупный релиз по 277 отчётам 1.1.42 с 125 устройств: Blu-ray `.m2ts` во встроенном плеере без VLC (кроме VC-1), починка ресинхронизации MKV и AVI, `StreamLoadControl` против дедлока буфера, отключение stuck-таймаутов Media3, доработка `PassthroughRestart`, 3 повтора на мусоре при старте, 1 пересборка плеера при сбое плеера или 4K-декодера посреди фильма, сообщение для неподдерживаемого 4K, FFmpeg вместо программного MPEG-4 Android, подписи безымянных дорожек (`#2 · AC-3 · 5.1`, `#1 · PGS`), VOB → VLC. |
| `v1.1.44` | 2026-12-09 | [`fec0e075`](https://github.com/cash94/TorrStream-Android/commit/fec0e0756f0a24dc3ff7235cf384cd5929af0fb4) | [v1.1.43…v1.1.44](https://github.com/cash94/TorrStream-Android/compare/v1.1.43...v1.1.44) | Исправление запуска не того сериала (если запускаемого файла нет в присланном списке — играть сам файл) и переключение живого `singleTask`-плеера после «Домой» в `onNewIntent`. |
| `test-readahead-1` *(prerelease)* | 2026-12-11 | [`2143bbdd`](https://github.com/cash94/TorrStream-Android/commit/2143bbddb5d7cee202bb6fefecd79849ed5fb62a) | [v1.1.44…test-readahead-1](https://github.com/cash94/TorrStream-Android/compare/v1.1.44...test-readahead-1) | Тестовая сборка упреждающего буфера вне кучи Java; указывает на тот же commit, что и `v1.1.45`. |
| `v1.1.45` | 2026-12-11 | [`2143bbdd`](https://github.com/cash94/TorrStream-Android/commit/2143bbddb5d7cee202bb6fefecd79849ed5fb62a) | [v1.1.44…v1.1.45](https://github.com/cash94/TorrStream-Android/compare/v1.1.44...v1.1.45) | Упреждающий кольцевой буфер в общей памяти (`SharedMemory`/`MemoryFile`), непрерывная подгрузка с TorrServer, настройка «Буфер» 30–200 МБ задаёт размер кольца (ExoPlayer — постоянные 32 МБ), старт и перемотка с 1 с загруженного вместо 2,5 с, мгновенная перемотка в пределах окна, секунды и % буфера в HUD. |
| `v1.1.46` | 2026-12-14 | [`e3a772d9`](https://github.com/cash94/TorrStream-Android/commit/e3a772d9d91759e1ac70bc2912dca2863cecddfd) *(также [`29a4d843`](https://github.com/cash94/TorrStream-Android/commit/29a4d843d102038612a4f30f535c2c241d73873f))* | [v1.1.45…v1.1.46](https://github.com/cash94/TorrStream-Android/compare/v1.1.45...v1.1.46) | Keep-alive в упреждающем буфере на долгой паузе при полном кольце (дочитывает 64 КБ раз в 20 с, чтобы сервер/прокси не рвал соединение и обрыв переподключался до «Пуска»); подстановка User-Agent WebView в фоновых OkHttp-запросах вместо `okhttp/3.12.13`. |

## 2. Детальный разбор находок

### 2.1. MKV `MatroskaResyncExtractor`: починка восстановления после `IndexOutOfBoundsException` (`v1.1.43`)

- **Проблема:** При битом размере EBML-элемента > 2 ГБ `DefaultEbmlReader` трактует длину как отрицательный `Int`, и `System.arraycopy` падает с `IndexOutOfBoundsException`. К моменту исключения `DefaultExtractorInput` уже испортил `peekBufferLength` (сотни МБ), поэтому прежнее восстановление из `v1.1.41` падало повторно при первом же пропуске (по заявлению авторов TorrStream — 13 отчётов в 1.1.42).
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `MatroskaResyncExtractor.kt`: вместо прямого вызова `recover()` на испорченном `input` ошибка сохраняется в `pendingError`, возвращается `Extractor.RESULT_SEEK` на `input.position` (`reopenToResync`), и поиск следующего кластера запускается уже на новом `ExtractorInput`. При внешнем `seek()` `pendingError` сбрасывается.
- **Есть ли у нас:** **Нет, у нас старая версия из `b7019a9a`.** В [MatroskaResyncExtractor.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/MatroskaResyncExtractor.kt#L65-L70) при `IndexOutOfBoundsException` напрямую вызывается `recover(input, seekPosition, e)`.
- **Оценка:** польза **высокая** (прямое исправление бага в уже перенесённом коде), трудоёмкость **низкая** (~25 строк + юнит-тест), риск **низкий**.
- **Лицензия:** GPL-3.0 (`b82283e9`). Файл уже адаптирован из TorrStream — оправдан **точечный перенос патча** с обновлением ссылки на commit в заголовке файла и в [third_party/playback-compat/README.md](../../legacy/third_party/playback-compat/README.md).

### 2.2. AVI `RobustAviExtractor`: беззнаковые размеры > 2 ГБ и ресинхронизация при битых чанках (`v1.1.43`)

- **Проблема:** При мусоре вместо заголовка чанка (например, TorrServer отдал не те байты) или размере бокса > 2 ГБ знаковый `int` уводил `pendingReposition` в отрицательную позицию, и загрузка падала (по заявлению авторов — 6 отчётов в 1.1.42). Также при `FOURCC_JUNK` не сбрасывалась позиция подсмотра (`resetPeekPosition`).
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `RobustAviExtractor.java` и `ChunkReader.java`: добавлены `unsigned(int)`, проверка `isPlausibleChunk()` (4 печатных ASCII, `size >= 0`, не выходит за `moviEnd`, `size <= MAX_SAMPLE_SIZE`), метод `ChunkReader.hasIndex()`, и `resync()` — сканирование чётных позиций до следующего чанка известной дорожки с синхронизацией `chunkReader.seekToPosition(...)`; добавлен `input.resetPeekPosition()` на `FOURCC_JUNK`.
- **Есть ли у нас:** **Нет, у нас старая версия из `b7019a9a`.** В [RobustAviExtractor.java](../../legacy/app-tv/src/main/java/app/plasmatv/tv/playback/avi/RobustAviExtractor.java#L315) пропуск бокса знаковый (`input.getPosition() + boxSize`), а в [RobustAviExtractor.java](../../legacy/app-tv/src/main/java/app/plasmatv/tv/playback/avi/RobustAviExtractor.java#L494-L500) отсутствуют `isPlausibleChunk()`, `resync()` и `resetPeekPosition()`.
- **Оценка:** польза **высокая** (исправление бага в уже перенесённом AVI-экстракторе), трудоёмкость **низкая** (~110 строк + юнит-тест), риск **низкий**.
- **Лицензия:** GPL-3.0 (`b82283e9`; основа AVI — Apache-2.0 Media3 1.11.1). Оправдан **точечный перенос патча** с сохранением уведомлений.

### 2.3. `StreamLoadControl`: дедлок «буфер полон, играть нечего», порог старта 1 с и отключение stuck-таймаутов Media3 (`v1.1.43`, `v1.1.45`)

- **Проблема:**
  1. `DefaultLoadControl` считает байтовый лимит (`targetBufferBytes`) по всем дорожкам файла, а длительность впереди (`bufferedDurationUs`) — по самой отстающей. На UHD-ремуксах с 8+ аудиодорожками или плохо перемешанных TS лимит 50–64 МБ заполняется раньше, чем приходит 0,5 с звука: загрузка стопорится, играть нечего, через 4 с Media3 падает с `StuckPlayerException` («stuck buffering and not loading», 7 отчётов 1.1.42 по заявлению авторов).
  2. На медленной торрент-раздаче Media3 через 10 минут ожидания буферизации или при неточной длительности файла закрывала плеер ошибкой (8 отчётов 1.1.42).
  3. Дефолтный порог старта/перемотки Media3 — 2,5 с; при быстром локальном/LAN-источнике лишние 1,5 с на каждой перемотке заметны.
- **Как решено:**
  - `StreamLoadControl.kt` ([`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), доработка [`2143bbdd`](https://github.com/cash94/TorrStream-Android/commit/2143bbddb5d7cee202bb6fefecd79849ed5fb62a)): в `shouldContinueLoading()` разрешается добирать сверх `targetBytes` (до `+64 МБ`, пока в Java heap остаётся запас `> 48 МБ`), если `bufferedDurationUs < 1 с`; `bufferForPlaybackMs` снижен до `1_000` мс (после rebuffer оставлено 5 с).
  - `InternalPlayerActivity.kt` ([`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057)): `setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)` и `setStuckPlayingNotEndingTimeoutMs(Int.MAX_VALUE)`. *(Дополнительно в TorrStream уже стоял `setDetachSurfaceTimeoutMs`, чтобы декодеры Amlogic/Tegra не падали при сворачивании.)*
- **Есть ли у нас:** **Нет.** В [PlayerLoadControl.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlayerLoadControl.kt#L17-L36) используется `DefaultLoadControl` с жёстким порогом `PLAYER_BUFFER_BYTES = 64 MiB` и `setPrioritizeTimeOverSizeThresholds(false)` — точно та конфигурация, которая ловит дедлок на многодорожечных 4K-ремуксах; `startSec = 1` в [PlayerBuffer.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/PlayerBuffer.kt#L32) применяется только при `custom = true`. В [PlaybackController.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt#L387-L396) stuck-таймауты и `detachSurfaceTimeoutMs` не заданы.
- **Оценка:** польза **высокая**, трудоёмкость **низкая** (~30–40 строк в наших файлах + юнит-тесты), риск **низкий** (резерв heap 48 МБ предотвращает OOM; поведение на 192 MiB heap Google TV проверить → A02, не проверено).
- **Лицензия:** GPL-3.0 (`b82283e9`, `2143bbdd`). **Хватит идеи** — легко реализовать самостоятельно в `PlayerLoadControl.kt` и `PlaybackController.kt`.

### 2.4. Восстановление при мусоре на старте и разовом сбое плеера / 4K-декодера посреди просмотра (`v1.1.43`)

- **Проблема:**
  1. На старте до первого кадра TorrServer иногда отдаёт не те байты → `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED`, `416`, `ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE` или `UnexpectedLoaderException`.
  2. Посреди просмотра сам плеер (`rendererFormat == null`, `FAILED_RUNTIME_CHECK`/`UNSPECIFIED`) или аппаратный 4K-декодер (`isAboveFullHd && hasFirstFrame`) разово спотыкается — переход на софт-декодер для 4K бессмысленен, а закрытие плеера портит просмотр.
  3. `StuckPlayerException` ошибочно классифицировался как ошибка видеодекодера.
  4. Счётчик перезапусков не сбрасывался после успешного просмотра, из-за чего длинный фильм на плохой раздаче исчерпывал лимит.
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `InternalPlayerActivity.kt`:
  - До 3 повторов открытия с растущей паузой (`2 с * n`) при ошибках контейнера/данных до первого кадра.
  - 1 пересборка плеера в ту же точку (`MAX_PLAYER_RESTARTS = 1`) при сбое плеера или сбое 4K-декодера после первого кадра; если просмотр после перезапуска прошёл > 60 с (`RESTART_HELPED_MS`), счётчик обнуляется.
  - `StuckPlayerException` исключён из `isVideoFailure()`.
- **Есть ли у нас:** **Нет.** В [PlaybackController.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt#L522-L566) реализованы только откаты: FFmpeg → system audio, DV7 → base layer, SW MPEG-4 → HW, и 1 исключение видеодекодера ([PlaybackFailure.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt#L71-L84)). Повторов при стартовом мусоре и пересборки при разовом сбое плеера/4K-декодера посреди фильма нет.
- **Оценка:** польза **высокая**, трудоёмкость **низкая/средняя**, риск **низкий** (важно ограничить повторы и не зацикливаться на постоянном 416 от отсутствующего файла).
- **Лицензия:** GPL-3.0 (`b82283e9`). **Хватит идеи** — логика встраивается в наш `PlaybackController.kt` / `PlaybackFailure.kt`.

### 2.5. Упреждающий кольцевой буфер вне кучи Java (`SharedMemory`) и keep-alive на паузе (`v1.1.45`, `v1.1.46`)

- **Проблема:**
  1. Буфер ExoPlayer ограничен кучей Java (~192 MiB на ТВ); когда он полон, ExoPlayer не читает поток, а потом читает рывками. По заявлению авторов TorrStream, на 4K-ремуксах 100–180 ГБ с внешним TorrServer (битрейт ~14 МБ/с при провалах раздачи до 6 МБ/с) это вызывало фризы.
  2. При долгой паузе с полным буфером сервер или прокси разрывает простаивающее TCP-соединение (или оно тихо умирает), что обнаруживается только после «Пуска» — после доедания кольца видео встаёт до таймаута чтения (30 с) или перемотки.
- **Как решено:**
  - Commit [`2143bbdd`](https://github.com/cash94/TorrStream-Android/commit/2143bbddb5d7cee202bb6fefecd79849ed5fb62a) (`ReadAheadBuffer.kt`, `ReadAheadDataSource.kt`, `RingMemories.kt`): отдельный поток непрерывно качает файл в кольцевой буфер в общей памяти вне кучи (`SharedMemory` на API 27+; у Plasma `minSdk = 28`, устаревший `MemoryFile` не нужен), с ограничением `min(totalMem / 8, availMem / 3)` (до 96 МБ на `isLowRamDevice`). Поток переходит в кольцо только после 8 МБ последовательного чтения (прыжки MKV-разборщика за Cues кольцо не сбрасывают); перемотка в пределах окна и пересборка плеера в ту же точку идут из памяти мгновенно; сетевые обрывы переподключаются с места без лимита (4xx отдаются плееру); у самого ExoPlayer буфер уменьшен до постоянных 32 МБ.
  - Commit [`e3a772d9`](https://github.com/cash94/TorrStream-Android/commit/e3a772d9d91759e1ac70bc2912dca2863cecddfd) (`ReadAheadBuffer.kt`): при полном кольце (пауза) раз в 20 с дочитывается 64 КБ за счёт половины заднего запаса (`backKeep`), что держит читателя на сервере живым и позволяет переподключиться ещё на паузе.
- **Есть ли у нас:** **Нет.** В [PlayerLoadControl.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlayerLoadControl.kt#L17) буфер — 64 МиБ в куче Java, источник — `DeferredOpenDataSource(DefaultHttpDataSource)` ([PlaybackController.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt#L391)), сетевые повторы — `StreamLoadPolicy` (10 попыток, ~40 с, [StreamLoadPolicy.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/StreamLoadPolicy.kt#L15-L29)).
- **Специфика Plasma TV:** В R1 наш основной движок — встроенный `nuvio-engine` с RAM-кешем 128 / 256 / 512 МиБ (по умолчанию 256 МиБ, решение 2026-12-07 в [11-decisions.md](../11-decisions.md#2026-12-07-владелец-настройки-встроенного-движка)), который уже держит поток в RAM на `127.0.0.1`. Второй большой RAM-буфер поверх 256 МиБ на телевизоре с 2 ГБ ОЗУ опасен по памяти (OOM/LMK). Поэтому для **внешнего TorrServer** польза высока (особенно на тяжёлых 4K-ремуксах и долгих паузах), а для встроенного движка кольцо либо не нужно, либо должно быть сильно ограничено (см. Q1).
- **Оценка:** польза **высокая** (для внешнего TorrServer и тяжёлых ремуксов), трудоёмкость **высокая** (~750 строк + интеграция с `PlayerBuffer`, `StagedStart` при переключении серий без закрытия плеера, освобождением в фоне и HUD), риск **средний/высокий** (бюджет ОЗУ на 2 ГБ ТВ в связке со встроенным движком; гонки при `StagedStart`).
- **Лицензия:** GPL-3.0 (`2143bbdd`, `e3a772d9`). Можно либо взять **идею** и спроектировать под нашу архитектуру (режим только для внешнего TorrServer или адаптивный бюджет), либо адаптировать `ReadAheadBuffer`/`ReadAheadDataSource` с сохранением уведомлений GPL-3.0.

### 2.6. Blu-ray `.m2ts` во встроенном плеере (`v1.1.43`)

- **Проблема:** Blu-ray/AVCHD (`.m2ts`, `.mts`) использует 192-байтовые пакеты (4 байта timestamp + 188 байт TS) и собственные `stream_type` HDMV (LPCM `0x80`, DTS/DTS-HD `0x82/0x85/0x86`, TrueHD `0x83`, E-AC-3 `0x84`, PGS `0x90`, VC-1 `0xEA`), а `TsExtractor` Media3 знает только 188 байт. По заявлению авторов TorrStream, это была крупнейшая причина сбоев в 1.1.42 — 74 из 277 отчётов (37 файлов с 20 устройств).
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `M2tsExtractor.kt` (191 строка) и `HdmvPayloadReaders.kt` (348 строк): на лету вырезаются 4 байта на пакет с пересчётом позиций и `SeekMap` для `TsExtractor`; `HdmvPayloadReaders` извлекает LPCM, ядро DTS, ядро AC-3 из TrueHD, E-AC-3, PGS, включает `FLAG_ALLOW_NON_IDR_KEYFRAMES` (иначе не работает перемотка по I-кадрам открытых GOP), отбрасывает вторичное видео/звук/меню/MVC (чтобы плеер не ждал их форматы). VC-1 и файлы без длительности отклоняются.
- **Есть ли у нас:** **Нет.** В [PlaybackExtractors.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackExtractors.kt#L15-L39) только `DefaultExtractorsFactory()` + обёртки AVI и MKV. Встроенного VLC у нас нет (есть внешний плеер).
- **Оценка:** польза **средняя** (если пользователи открывают BDMV-раздачи напрямую без ремукса в MKV), трудоёмкость **средняя** (~540 строк + тесты), риск **средний** (краевые случаи Blu-ray, TrueHD без AC-3 ядра, отсутствие длительности; проверка на реальных `.m2ts` → A02, не проверено).
- **Лицензия:** GPL-3.0 (`b82283e9`). Код самодостаточный; при решении брать — **перенос кода** с проверкой commit и записью в `third_party/playback-compat/README.md` и notices.

### 2.7. Понятное сообщение для 4K на устройстве без 4K-декодера и запрет софт-отката для 4K (`v1.1.43`)

- **Проблема:** У HD-телевизоров и старых приставок есть аппаратный HEVC/AV1 декодер, но только до 1080p. После отказа декодера на 4K попытка переключиться на программный декодер даёт слайд-шоу, а общая ошибка не объясняет причину.
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `InternalPlayerActivity.kt:3245-3256`: **после фактического отказа** видеодекодера на кадре `> 1920×1088` проверяется `it.hardwareAccelerated && it.isVideoSizeAndRateSupportedV21(width, height, ...)`. Проверка делается именно после отказа, т.к. часть устройств занижает заявленный размер, но фактически играет. Если 4K не поддерживается — выдаётся понятное сообщение.
- **Есть ли у нас:** **Частично.** [DeviceCapabilities.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/DeviceCapabilities.kt#L20-L48) проверяет только наличие кодека без размера 4K; [PlaybackFailure.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt#L71-L84) (`videoFallbackDecoder`) не запрещает откат 4K HEVC/H.264 на программный `FfmpegVideoRenderer`, а [PlaybackFailure.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt#L103-L105) показывает общую ошибку декодирования без уточнения про 4K.
- **Оценка:** польза **средняя**, трудоёмкость **низкая**, риск **низкий**.
- **Лицензия:** GPL-3.0 (`b82283e9`). **Хватит идеи.**

### 2.8. MPEG-4 ASP (XviD/DivX): исключение системного программного декодера Android (`v1.1.43`)

- **Проблема:** Программный декодер Android для MPEG-4 рассчитан на 352×288, но берётся за любой размер и падает на первом кадре.
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `InternalPlayerActivity.kt:901-910`: фильтр `MediaCodecSelector` для `VIDEO_MP4V` пропускает только `hardwareAccelerated`, иначе сразу FFmpeg.
- **Есть ли у нас:** **В основном уже решено иначе.** В [PlaybackRenderers.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackRenderers.kt#L77-L87) для SD MPEG-4 (`≤ 1024×576`) `FfmpegVideoRenderer` уже стоит *перед* MediaCodec. Пробел остался только для MPEG-4 > 1024×576 (например, 720p XviD) или после отката `preferSoftwareMpeg4 = false`: в [PlaybackRenderers.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackRenderers.kt#L40-L43) `MediaCodecSelector` всё ещё может вернуть системный программный декодер MPEG-4.
- **Оценка:** польза **низкая**, трудоёмкость **минимальная** (2 строки в `PlaybackRenderers.kt`), риск **минимальный**.
- **Лицензия:** GPL-3.0 (`b82283e9`). **Хватит идеи.**

### 2.9. Подписи безымянных дорожек (`#2 · AC-3 · 5.1`, `#1 · PGS`) (`v1.1.43`)

- **Проблема:** В `.m2ts` (и части MKV) у дорожек нет имени и языка — список показывал неразличимые строки или сырой MIME `application/pgs`.
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `InternalPlayerActivity.kt:2889-2923`: при пустых `label` и `language` выводится `#<номер> · <кодек>` (+ каналы).
- **Есть ли у нас:** **Почти полностью есть.** В [TrackRules.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/TrackRules.kt#L111-L154) кодеки и субтитры (`AC-3`, `E-AC-3`, `DTS`, `DTS-HD`, `TrueHD`, `PCM`, `PGS` и т.д.) уже красиво форматируются во второй строке `details()`, а в `shortName()` выводится «Язык не указан». Не хватает лишь порядкового номера `#N`, если безымянных дорожек несколько подряд.
- **Оценка:** польза **низкая** (нужно в основном в паре с `.m2ts`), трудоёмкость **минимальная**, риск **минимальный**.
- **Лицензия:** GPL-3.0 (`b82283e9`). **Хватит идеи.**

### 2.10. Доработка `PassthroughRestart` при перемотке и зависании аудиовыхода (`v1.1.43`)

- **Проблема:** По заявлению авторов TorrStream, повторное переоткрытие аудиовыхода через 0,1–0,4 с после перемотки на ходу вешало битстрим на ТВ, Xiaomi и приставках Amlogic — через 10 с плеер сваливался в PCM (большая часть из 20 отчётов 1.1.42). Иногда выход зависал после пересоздания и без перемотки.
- **Как решено:** Commit [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057), `PassthroughRestart.kt`: защёлка `pending` взводится только при перемотке на паузе (`!player.playWhenReady`), а не на ходу; добавлен `checkStall()` через 3 с — если позиция не сдвинулась на 1 с, делается `seekInPlace` и дальнейшие пересоздания отключаются (`disabled = true`) до конца просмотра.
- **Есть ли у нас:** **Passthrough отложен после R1 (A29)** ([11-decisions.md](../11-decisions.md#2026-11-30-владелец-состав-r1), решение 2026-12-14). В коде Plasma этого механизма пока нет.
- **Оценка:** польза **средняя для A29** (после R1), для R1 — не применимо; аппаратное поведение → A02/A29, не проверено.
- **Лицензия:** GPL-3.0 (`b82283e9`; исходная идея из Just+ Player, Unlicense). **Сохранить как заметку для A29.**

### 2.11. Прочие изменения, не применимые к Plasma TV

- **Выход двойным нажатием «Назад» (`v1.1.42`, [`9a883107`](https://github.com/cash94/TorrStream-Android/commit/9a8831071b97546557669dbb7ab50f7af9bd5e8a)):** реализация завязана на WebView/LAMPA (`AndroidJS.kt`, `config.js: rootBackPress`). WebView/LAMPA нам запрещены; в Plasma нативная навигация Compose for TV ([25-navigation.md](../25-navigation.md)).
- **Запуск чужого сериала и `onNewIntent` плеера (`v1.1.44`, [`fec0e075`](https://github.com/cash94/TorrStream-Android/commit/fec0e0756f0a24dc3ff7235cf384cd5929af0fb4)):** баги специфичны для связки WebView-плейлиста и отдельной `InternalPlayerActivity` с `launchMode="singleTask"`. В Plasma плеер — экран внутри единственной [MainActivity.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/MainActivity.kt#L65-L74), где `onNewIntent` уже обрабатывает `plasma://` deep links, а [PlaybackController.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt#L284-L287) освобождает плеер при уходе в фон.
- **User-Agent WebView в OkHttp (`v1.1.46`, [`29a4d843`](https://github.com/cash94/TorrStream-Android/commit/29a4d843d102038612a4f30f535c2c241d73873f)):** решает проблему Cloudflare на серверах TorrStream, маскируя OkHttp под WebView + `lampa_client`. У нас нет WebView и серверов TorrStream; при необходимости собственный `User-Agent: PlasmaTV/<version>` добавляется одной строкой без заимствований.
- **DVD `.vob` (`VIDEO_PS`) → VLC (`v1.1.43`, [`b82283e9`](https://github.com/cash94/TorrStream-Android/commit/b82283e91bd650401466d95b62709b6e280d0057)):** у Plasma нет встроенного libVLC ([16-reference-torrstream.md](../16-reference-torrstream.md#что-не-берём)); при желании можно лишь подсказывать внешний плеер.

## 3. Итог: что брать, что отложить, что не нужно

### Брать

1. **P1 — Починить ресинхронизацию MKV и AVI (точечный перенос из `b82283e9`, GPL-3.0):**
   Доперенести `reopenToResync` в `MatroskaResyncExtractor.kt` и `unsigned` + `isPlausibleChunk`/`resync` + `resetPeekPosition` в `RobustAviExtractor.java`/`ChunkReader.java`, добавить юнит-тесты и обновить commit в заголовках и `third_party/playback-compat/README.md`.
2. **P1 — Убрать дедлок буфера и ложные stuck-таймауты Media3 (только идея):**
   В `PlayerLoadControl.kt` разрешить добор сверх `targetBufferBytes` (до +64 МБ при резерве heap > 48 МБ), когда `bufferedDurationUs < 1 с`, и снизить дефолтный `bufferForPlaybackMs` до 1 с; в `PlaybackController.kt` отключить `stuckBufferingDetectionTimeoutMs` и `stuckPlayingNotEndingTimeoutMs` (и задать безопасный `detachSurfaceTimeoutMs`).
3. **P1 — Умные повторы на стартовом мусоре и пересборка при разовом сбое плеера/4K (только идея):**
   В `PlaybackController.kt` / `PlaybackFailure.kt` добавить до 3 повторов с паузой при ошибках контейнера/данных до первого кадра, 1 пересборку плеера на месте при сбое плеера (`rendererFormat == null`) или 4K-декодера после первого кадра (со сбросом счётчика через 60 с), и исключить `StuckPlayerException` из ошибок видеодекодера.
4. **P2 — Запретить софт-откат для 4K и уточнить ошибку 4K (только идея):**
   В `PlaybackFailure.kt` не отправлять 4K (`> 1920×1088`) в программный `FfmpegVideoRenderer`, а после отказа аппаратного декодера проверять `isVideoSizeAndRateSupportedV21` и показывать понятное сообщение; заодно в `PlaybackRenderers.kt` отфильтровать системный программный MPEG-4 декодер.

### Посмотреть позже

- **Упреждающий буфер вне кучи (`SharedMemory`) + keep-alive на паузе (`v1.1.45`–`v1.1.46`):**
  Очень сильная идея для тяжёлых 4K-ремуксов и долгих пауз через **внешний TorrServer**, но требует аккуратного согласования бюджета ОЗУ со встроенным движком (256 МиБ RAM-кеш) и `StagedStart` при переключении серий. Вернуться после базовых замеров A02 на Google TV, 4K HDR (см. Q1).
- **Blu-ray `.m2ts` (`M2tsExtractor` + `HdmvPayloadReaders`, `v1.1.43`):**
  Переносить (с проверкой GPL-3.0 и нумерацией безымянных дорожек `#N` в `TrackRules.kt`), если в сценариях пользователей подтвердится востребованность прямых BDMV-раздач без ремукса в MKV (см. Q2).
- **Доработки `PassthroughRestart` (`v1.1.43`):**
  Учесть при реализации задачи **A29 (passthrough, после R1)** — не пересоздавать аудиовыход при перемотке на ходу и отключать пересоздания при зависании позиции.

### Не нужно

- **Выход двойным «Назад» (`v1.1.42`):** WebView/LAMPA-реализация запрещена; нативная навигация Plasma описана в [25-navigation.md](../25-navigation.md).
- **Фикс плейлиста и `onNewIntent` плеера (`v1.1.44`):** специфично для архитектуры TorrStream (`WebView` + отдельная `singleTask` Activity).
- **User-Agent WebView + `lampa_client` (`v1.1.46`):** специфично для серверов TorrStream и их Cloudflare.
- **Перенаправление DVD `.vob` в libVLC (`v1.1.43`):** встроенного libVLC у нас нет.

## Открытые вопросы

- Q1: Нужен ли упреждающий `SharedMemory`-буфер с keep-alive (`v1.1.45`–`v1.1.46`) в R1 только для режима внешнего TorrServer или отложить до замеров реальных 4K-ремуксов на Google TV, 4K HDR (A02)?
- Q2: Входит ли воспроизведение сырых Blu-ray `.m2ts` (BDMV-папок без ремукса в MKV) в R1 или перенести после R1?
