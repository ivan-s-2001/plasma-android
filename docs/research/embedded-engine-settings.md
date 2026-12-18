# Настройки встроенного торрент-движка: что настраивается, что показывает Nuvio и что перенести в Plasma

> **Архив.** Исследование от 2026-12-07. Не нормативен: действующие правила — [06-torrents.md](../06-torrents.md), решения — [11-decisions.md](../11-decisions.md). Отменённых выводов нет.
>
> **Статус:** черновик для решения владельца. Код приложения и движка не менялся; настройки не реализованы.

## Коротко

- **Движок даёт 14 параметров конфига создания** (C API `nuvio_engine_config` / Kotlin `NuvioEngineConfig`): каталоги, кеш в памяти и на диске, профиль раздачи, режим хранения, порт, отдача, два таймаута, TLS-бандл, UPnP/NAT-PMP. Всё остальное в libtorrent-сессии зашито кодом.
- **NuvioTV показывает пользователю только 4 настройки движка**: включение P2P, скрытие статистики, профиль раздачи и размер торрент-кеша (только память / без кеша / 2 / 5 / 10 ГБ), плюс кнопку очистки кеша. Остальное (отдача, порт, таймауты) задаётся кодом или умолчаниями.
- **Plasma сейчас отдаёт пользователю только порт и проброс портов** (`torrent.listenPort`, `torrent.portMapping`), остальные параметры движка зафиксированы в `EmbeddedEngineService`: 64 МиБ памяти, 2 ГиБ диска, профиль Balanced, отдача без лимита.
- **«Буфер по времени» в NuvioTV — это не настройка движка**, а буферы Media3 (ExoPlayer): вкл/выкл пользовательского буфера и длительности min/max/initial/after-rebuffer/back buffer в секундах, целевой размер в МБ. Они не доходят до торрент-движка.
- **Экран «Параметры TorrServer» из ветки `contributor/pq1-torrserver-settings` напрямую не переиспользуется для встроенного движка**: его модель привязана к HTTP-полям TorrServer (`CacheSize`, `ReaderReadAHead`, …) и снимку ответа сервера. Переиспользуются UI-паттерны (группы, stepper, switch, сброс, тосты), а не модель и клиент.
- **Предложение для R1:** группа «Кеш» (кеш в памяти, дисковый кеш, занято/очистить), группа «Сеть» (порт и проброс — уже есть; профиль раздачи; отдача) и свёрнутая «Дополнительно» (таймаут неактивного потока, режим хранения). Всё, кроме очистки кеша, применяется при следующем старте движка, потому что конфиг читается только в `nuvio_engine_create`; горячих сеттеров в API нет.
- **Решение владельца 2026-12-07** изменило часть предложения: встроенный движок работает только с кешем в оперативной памяти (дисковый кеш исключён из-за износа флеш-памяти), объём кеша 128/256/512 МиБ (по умолчанию 256), профиль раздачи, отдача выключена или без лимита. Подробности и закрытие Q1–Q6 — в разделе [«Решение владельца 2026-12-07»](#решение-владельца-2026-12-07).

## Источники и метод

Исследование 2026-12-07. Код не менялся, сборки не запускались, эмулятор и ТВ не использовались. Всё сказанное о поведении движка и NuvioTV — **по чтению исходников, не проверено запуском**.

| Источник | Что проверено |
| --- | --- |
| `plasma-media/nuvio-engine`, локальная копия `../nuvio-engine`, ветка `main`, commit `4a16db3` | Kotlin/JNI API, C API, конфиг libtorrent-сессии, планировщик, кеш, README. Поставленный в Plasma AAR `v0.1.8-plasma.1` — это тег `f8d456b`; `git diff --stat v0.1.8-plasma.1..HEAD -- src include platform` пуст, то есть код в `main` совпадает с тегом |
| `NuvioMedia/NuvioTV`, commit `100632ba5e4240ee6336ac387fb3db362dab6a4e` (2026-12-07, HEAD ветки `dev`), клон в `/tmp/opencode/NuvioTV` | Экраны настроек воспроизведения и P2P, модели настроек, применение конфига движка. `LICENSE` — GNU GPL v3, `README.md:32` — «GNU General Public License v3.0». Код UI не копировался |
| Plasma TV, ветка `contributor/research-engine-settings` | `SettingKeys`, `EmbeddedEngineService`, `AppContainer`, `SettingsScreen`, [06-torrents.md](../06-torrents.md), [27-ui-performance.md](../27-ui-performance.md) |
| Plasma TV, ветка `contributor/pq1-torrserver-settings` (commit `1feb7df`) | Модель и экран «Параметры TorrServer», макет `settings-torrserver.html`, клиент `POST /settings` |

Ссылки на локальные клоны NuvioTV и nuvio-engine даны как `файл:строка` без markdown-ссылок: эти клоны не входят в репозиторий.

## 1. Настраиваемые параметры движка в форке

### 1.1 Публичный конфиг создания (Kotlin/JNI и C API)

Kotlin: `platform/android/engine/src/main/kotlin/com/nuvio/engine/NuvioEngineConfig.kt:22-37` (Android) и `platform/jvm/src/main/kotlin/com/nuvio/engine/NuvioEngineConfig.kt:22-37` (JVM; отличие только в проверке путей, `:72-80`). C: `include/nuvio_engine/nuvio_engine.h:52-73`, версия API 3 (`:13`). Умолчания C — `src/core/engine.cpp:36-42` и `:211-242`, проверки — `src/core/engine.cpp:85-113`, `:300-400` и `NuvioEngineConfig.kt:38-67`.

| Параметр Kotlin / C | Тип | Умолчание | Диапазон и проверка | Что делает | file:line |
| --- | --- | --- | --- | --- | --- |
| `dataDirectory` / `data_directory` | `File` / `const char*` | обязателен | непустой путь; на JVM ещё без NUL и ≤ 16384 байт | Каталог состояния: `nuvio-engine-state/listen-port`, `session.dht`, `resume/`, TLS-бандл по умолчанию | `NuvioEngineConfig.kt:23`, `nuvio_engine.h:54`, `engine.cpp:314-319`, `PersistentListenPort.kt:5-24` |
| `cacheDirectory` / `cache_directory` | `File` / `const char*` | обязателен | то же | Корень payload и дискового кеша (`payload/`) | `NuvioEngineConfig.kt:24`, `nuvio_engine.h:55` |
| `memoryCacheCapacityBytes` / `memory_cache_capacity_bytes` | `Long` / `uint64` | 64 МиБ | ≥ 0 | LRU-кеш проверенных кусков в RAM (`VerifiedPieceCache`); кусок больше ёмкости не кешируется | `NuvioEngineConfig.kt:25`, `nuvio_engine.h:56`, `libtorrent_backend.cpp:963`, `verified_piece_cache.cpp:17,44-48` |
| `diskCacheCapacityBytes` / `disk_cache_capacity_bytes` | `Long` / `uint64` | 2 ГиБ | ≥ 0 | Квота payload на диске (`DiskCacheManager`); она же задаёт бюджет удержания и read-ahead потока | `NuvioEngineConfig.kt:26`, `nuvio_engine.h:57`, `libtorrent_backend.cpp:943-946,964`, `libtorrent_stream_bridge.cpp:82-88` |
| `torrentProfile` / `torrent_profile` | enum `NuvioTorrentProfile` {Soft=0, Balanced=1, Fast=2} | Balanced | только 3 значения | Лимит соединений 35/120/200, скорость установления соединений и connect boost 35/120/200 | `NuvioEngineConfig.kt:27`, `nuvio_engine.h:39-44,68`, `libtorrent_backend.cpp:70-82,124-132` |
| `storageMode` / `storage_mode` | enum `NuvioStorageMode` {Disk=0, Memory=1} | Disk | только 2 значения | Хранить куски в `MemoryPieceStore` вместо диска | `NuvioEngineConfig.kt:28`, `nuvio_engine.h:46-50,69`, `libtorrent_backend.cpp:226-236,947` |
| `memoryStorageCapacityBytes` / `memory_storage_capacity_bytes` | `Long` / `uint64` | 256 МиБ | > 0 при `storageMode=Memory` | Бюджет удержания кусков в памяти (не жёсткая аллокация) | `NuvioEngineConfig.kt:29`, `nuvio_engine.h:70`, `engine.cpp:335-340`, `libtorrent_backend.cpp:964` |
| `listenPort` / `listen_port` | `Int` / `uint16` | 0 | 0…65535 | Порт BitTorrent TCP/UDP; 0 — выбрать свободный один раз и сохранить в `dataDirectory`. HTTP-поток всегда на 127.0.0.1 со своим портом | `NuvioEngineConfig.kt:30`, `nuvio_engine.h:58-59`, `network_settings.hpp:10-19`, `PersistentListenPort.kt:5-24` |
| `uploadMode` / `upload_mode` | enum `NuvioUploadMode` {Disabled=0, Unlimited=1, Limited=2} | Unlimited | только 3 значения | Политика отдачи: выключена, без лимита, с лимитом | `NuvioEngineConfig.kt:31`, `nuvio_engine.h:32-37,61`, `libtorrent_backend.cpp:162-170` |
| `uploadLimitBytesPerSecond` / `upload_limit_bytes_per_second` | `Long` / `uint64` | 0 | > 0 только при `Limited`; 0 при `Disabled`/`Unlimited` | Лимит скорости отдачи | `NuvioEngineConfig.kt:32`, `nuvio_engine.h:62`, `engine.cpp:85-94` |
| `streamInactivityTimeoutMilliseconds` / `stream_inactivity_timeout_milliseconds` | `Int` / `uint32` | 30 000 мс | ≥ 0; 0 отключает | Закрыть поток, если по нему нет запросов и активных спросов | `NuvioEngineConfig.kt:33`, `nuvio_engine.h:63`, `libtorrent_stream_bridge.cpp:805-841` |
| `warmTorrentTimeoutMilliseconds` / `warm_torrent_timeout_milliseconds` | `Int` / `uint32` | 60 000 мс | ≥ 0; 0 отключает | Через сколько раздача без потока сохраняется и ставится на паузу (quiesce) | `NuvioEngineConfig.kt:34`, `nuvio_engine.h:65`, `libtorrent_backend.cpp:1468-1490` |
| `tlsCaBundle` / `tls_ca_bundle_path` | `File?` / `const char*` | `null` → системное хранилище Android | файл 1 байт…16 МиБ | CA-бандл для HTTPS-трекеров | `NuvioEngineConfig.kt:35,62-67`, `nuvio_engine.h:67`, `NuvioEngine.kt:464-466`, `libtorrent_backend.cpp:142-147` |
| `enablePortMapping` / `enable_port_mapping` | `Boolean` / `uint32` | `true` (1) | 0/1 | Включить UPnP и NAT-PMP в libtorrent | `NuvioEngineConfig.kt:36`, `nuvio_engine.h:71-72`, `network_settings.hpp:22-23` |

### 1.2 Операции времени выполнения (не конфиг)

| Операция | Параметры | Что делает | file:line |
| --- | --- | --- | --- |
| `prepareStream` / `preloadStream` | `minimumContiguousBytes` 0…64 МиБ | После подготовки потока читает первые N байт через loopback Range-запрос и ждёт, пока они не появятся в статистике потока | `NuvioEngine.kt:125-167,200-253,431-438` |
| `reclaimDiskCache` | `targetBytes` ≥ 0; 0 — весь незащищённый кеш | Горячее удаление дискового кеша; событие `DISK_CACHE_RECLAIMED` | `NuvioEngine.kt:269-274`, `nuvio_engine.h:294-298`, `libtorrent_backend.cpp:526-560` |
| Статистика | — | Счётчики кеша, пиров, скоростей, очередей для будущего экрана: `nuvio_engine_stats` и `nuvio_engine_stream_stats` | `nuvio_engine.h:134-211`, `NuvioEngine.kt:169-198,347-409` |

### 1.3 Что задаёт C++ при создании libtorrent-сессии

`make_settings` — `src/torrent/libtorrent_backend.cpp:114-180`; константы — `:48-62`; профили — `:70-82`; порт и проброс — `src/torrent/network_settings.hpp:8-24`.

| Параметр libtorrent | Значение | Настраивается пользователем? | file:line |
| --- | --- | --- | --- |
| `user_agent` | `Nuvio Engine/0.1.7` | нет | `libtorrent_backend.cpp:117` |
| `listen_interfaces` | `0.0.0.0:<port>,[::]:<port>` | через `listenPort` | `network_settings.hpp:18-19` |
| `max_retry_port_bind`, `listen_system_port_fallback` | 0, false | нет | `network_settings.hpp:20-21` |
| `enable_upnp`, `enable_natpmp` | `enablePortMapping` | да, `enablePortMapping` | `network_settings.hpp:22-23` |
| `enable_dht` | true | нет (всегда) | `libtorrent_backend.cpp:119` |
| `enable_lsd` | true | нет (всегда) | `libtorrent_backend.cpp:120` |
| `announce_to_all_tiers`, `announce_to_all_trackers` | true | нет | `libtorrent_backend.cpp:121-122` |
| `close_redundant_connections` | false | нет | `libtorrent_backend.cpp:123` |
| `connections_limit` | 35 / 120 / 200 | через профиль | `libtorrent_backend.cpp:124` |
| `peer_connect_timeout` | 3 с | нет | `libtorrent_backend.cpp:125` |
| `handshake_timeout` | 20 с | нет | `libtorrent_backend.cpp:126` |
| `min_reconnect_time` | 4 с | нет | `libtorrent_backend.cpp:127` |
| `connection_speed` | 35 / 120 / 200 | через профиль | `libtorrent_backend.cpp:128-131` |
| `torrent_connect_boost` | 35 / 120 / 200 | через профиль | `libtorrent_backend.cpp:132` |
| `request_timeout` | 4 с | нет | `libtorrent_backend.cpp:133` |
| `request_queue_time` | 1 с | нет | `libtorrent_backend.cpp:134` |
| `tick_interval` | 500 мс; 100 мс при активном потоке | нет | `libtorrent_backend.cpp:135,57,62,1674-1691` |
| `enable_outgoing_utp` | false | нет | `libtorrent_backend.cpp:136` |
| `max_out_request_queue` | 64 | нет | `libtorrent_backend.cpp:137-140` |
| `whole_pieces_threshold` | 0 | нет | `libtorrent_backend.cpp:141` |
| `nuvio_ssl_ca_bundle` (патч форка) | путь TLS-бандла | через `tlsCaBundle` | `libtorrent_backend.cpp:142-147` |
| `alert_mask` | фиксированный набор категорий | нет | `libtorrent_backend.cpp:148-161` |
| `upload_rate_limit` | лимит, только при `Limited` | через `uploadLimitBytesPerSecond` | `libtorrent_backend.cpp:162-167` |
| `unchoke_slots_limit` | 0, только при `Disabled` | через `uploadMode` | `libtorrent_backend.cpp:168-170` |
| DHT/LSD/UPnP/NAT-PMP при тестовых хуках | выключены | только тесты | `libtorrent_backend.cpp:171-178` |
| UPnP/NAT-PMP при остановке | выключены | нет | `libtorrent_backend.cpp:573-576` |

**Не задаются вовсе** и работают на умолчаниях libtorrent: PEX (`enable_pex`), шифрование (`in_enc_policy`, `out_enc_policy`, `allowed_enc_level`), лимит скачивания (`download_rate_limit`), число слотов раздачи (`active_downloads`, `active_seeds`), DHT bootstrap-узлы. То есть DHT и LSD включены всегда, PEX и шифрование — по умолчанию libtorrent, а лимита скачивания в движке нет.

### 1.4 Производные параметры планировщика, удержания и кеша

Их нельзя задать извне: они выводятся из конфига или зашиты.

| Параметр | Значение | Как получается | file:line |
| --- | --- | --- | --- |
| Readahead | 64…256 МиБ | `clamp(diskCacheCapacity/4, 64 МиБ, 256 МиБ)` | `libtorrent_stream_bridge.cpp:55-56,82-88` |
| Критическое окно | 8 МиБ, ≤ 16 кусков | зашито | `libtorrent_stream_bridge.cpp:52-53` |
| Окно воспроизведения | 32 МиБ | зашито | `libtorrent_stream_bridge.cpp:54` |
| Хвост метаданных | 2 МиБ | зашито | `libtorrent_stream_bridge.cpp:57` |
| Удержание позади позиции | 64 МиБ; 16 МиБ в режиме памяти | зашито | `libtorrent_stream_bridge.cpp:59-60` |
| Кромка и гистерезис удержания | 8 МиБ и 32 МиБ | зашито | `libtorrent_stream_bridge.cpp:61-62` |
| Резерв свободного места | 512 МиБ | зашито | `libtorrent_stream_bridge.cpp:63` |
| Проверка удержания | 1 с | зашито | `libtorrent_stream_bridge.cpp:65` |
| Освобождение диапазонов | 250 мс, льгота 1 с | зашито | `libtorrent_stream_bridge.cpp:66-67` |
| Ожидание куска | 60 с | зашито | `libtorrent_stream_bridge.cpp:51` |
| Классы приоритета | blocking, critical, playback, metadata_tail, readahead → top/default/low | зашито | `libtorrent_stream_bridge.cpp:134-151` |
| Дедлайн куска по порядку | `min(ordinal × 100, 2000)` мс | зашито | `libtorrent_stream_bridge.cpp:153-156` |
| Вытеснение дискового кеша | по времени последнего использования файлов payload, защищены активные раздачи | зашито | `disk_cache_manager.hpp:29-40`, `libtorrent_backend.cpp:596-620,1357-1390` |
| Кеш в памяти | LRU на `memoryCacheCapacityBytes` | из конфига | `verified_piece_cache.hpp:34-52` |
| Кеш в памяти-хранилище | без собственной квоты; бюджет задаёт план удержания | из конфига | `memory_piece_store.hpp:18-46`, `libtorrent_backend.cpp:964` |

### 1.5 Чего в движке нет

- Отдельной настройки «буфер по времени» (секунды буфера) — есть только таймауты неактивности и прогрева.
- Процентов предзагрузки и упреждающего чтения как в TorrServer: readahead выводится из дискового кеша, а не задаётся пользователем.
- Лимита скорости скачивания, точного числа соединений, режима ретрекеров, пути сохранения раздачи, удаления кеша при закрытии как переключателя: политика Plasma удаляет payload после последней сессии, а путь задаёт приложение.
- Горячего применения настроек: `NuvioEngineConfig` читается только в `NuvioEngine.create` (`NuvioEngine.kt:458-490`); единственная горячая операция — `reclaimDiskCache`.

## 2. Как это показано пользователю в NuvioTV

### 2.1 Где искали

Репозиторий `NuvioMedia/NuvioTV`, commit `100632ba5e4240ee6336ac387fb3db362dab6a4e` от 2026-12-07 (HEAD ветки `dev`). `LICENSE` — полный текст GNU GPL v3, `README.md:30-32` указывает «GNU General Public License v3.0». Код UI не копировался; ниже только перечень возможностей.

Настройки движка лежат на экране «Playback» в двух сворачиваемых секциях: **P2P Streaming** и **Buffer & Network** (`PlaybackSettingsModel.kt:22-37`, `PlaybackSettingsSections.kt:110-111`).

### 2.2 Секция «P2P Streaming» — это действительно настройки торрент-движка

`PlaybackP2pSettings.kt:24-66`; подписи — `strings.xml:1930-1959`; модель — `TorrentSettings.kt:23-43`.

| Пункт | Подпись | Тип | Умолчание | Варианты | Что делает с движком |
| --- | --- | --- | --- | --- | --- |
| Включить P2P | «Enable P2P» | переключатель с диалогом согласия | выкл | вкл/выкл | Ворота воспроизведения торрентов, не параметр движка (`TorrentSettings.kt:38`) |
| Скрыть статистику торрента | «Hide torrent stats» | переключатель | вкл | вкл/выкл | Только UI: скрывает буфер, сиды, пиры, скорость (`TorrentSettings.kt:40`) |
| Профиль торрента | «Torrent profile» | выбор из списка | Balanced | Soft / Balanced / Fast | `torrentProfile` → `connections_limit`, `connection_speed`, `connect_boost` 35/120/200 (`TorrentEngineConfig.kt:28-32`) |
| Размер торрент-кеша | «Torrent cache size» | выбор из списка | 2 ГБ | Только память / Без постоянного кеша / 2 ГБ / 5 ГБ / 10 ГБ | `storageMode` (только память) и `diskCacheCapacityBytes` 0/0/2/5/10 ГиБ (`TorrentEngineConfig.kt:21-27`, `TorrentSettings.kt:29-35`) |
| Очистить торрент-кеш | «Clear torrent cache» | действие со строкой занятости | — | — | `reclaimDiskCache(0L)`; недоступно во время воспроизведения (`TorrentService.kt:95-115`) |

Задано в коде, но в UI не найдено:

- `enableUpload` (по умолчанию `true`) → `uploadMode = Unlimited` или `Disabled` (`TorrentEngineConfig.kt:33-37`); сеттера в UI при чтении не найдено.
- `streamInactivityTimeoutMilliseconds = 0` жёстко (`TorrentEngineConfig.kt:38`).
- `memoryStorageCapacityBytes` = 1/8 RAM, зажатой в 128…512 МиБ; на low-RAM 128 МиБ (`TorrentEngineConfig.kt:41-50`, `TorrentService.kt:353-365`).
- Кеш в памяти, таймаут прогрева, порт и проброс не задаются → умолчания движка: 64 МиБ, 60 с, 0 (выбрать и сохранить), true.

### 2.3 Секция «Buffer & Network» — настройки плеера и HTTP-кеша, не торрент-движка

`PlaybackBufferNetworkSettings.kt:33-104`; умолчания — `PlayerSettingsDataStore.kt:242-260,414-430,500-504`.

| Пункт | Тип | Умолчание | Диапазон | Куда применяется |
| --- | --- | --- | --- | --- |
| ExoPlayer Native Memory | переключатель | выкл | — | Media3-аллокатор |
| Пользовательские буферы воспроизведения | переключатель | выкл | — | Media3 `LoadControl` |
| Мин. длительность буфера | слайдер | 15 с | 5…120 с (5…1200 в native-режиме), шаг 5/10 с | Media3 |
| Макс. длительность буфера | слайдер | 45 с | 5…max, шаг 5/10 с | Media3 |
| Буфер до старта | слайдер | 5 с | 1…60 с | Media3 |
| Буфер после перебуферизации | слайдер | 3 с | 1…120 с | Media3 |
| Back buffer | слайдер | 0 с | 0…120 с, шаг 5 с | Media3 |
| Целевой размер буфера | слайдер | 50 МБ | ≥ 50 МБ, шаг 25 МБ, до 4096 МБ с «разрешить большой буфер» | Media3 |
| Управляемый бюджет памяти | переключатель | вкл по умолчанию бюджета | — | Ограничивает целевой буфер памятью устройства |
| VOD-кеш на диске | переключатель + авто/ручной ра��мер | выкл, авто | 100…65536 МБ | HTTP-кеш плеера, не торрент-движок |
| Параллельная сеть | переключатель + соединения + размер чанка | выкл, 2…4 соединения, чанк 256 КБ…128 МБ | до 16 соединений в native-режиме | HTTP-загрузка |

Именно сюда относится «буфер по времени (вкл/выкл)» из запроса владельца: это пользовательские буферы Media3, а не параметры движка.

### 2.4 Как NuvioTV применяет изменения

`TorrentService.ensureEngine` строит ключ конфигурации из `uploadEnabled`, `torrentProfile`, `cacheSize`; при изменении ключа старый движок закрывается и создаётся новый (`TorrentService.kt:316-350`). То есть Nuvio применяет настройки движка перезапуском сессии, а не горячим сеттером. Очистка кеша — горячая операция.

## 3. Что уже есть в Plasma

### 3.1 Встроенный движок

| Чт�� | Факт | file:line |
| --- | --- | --- |
| Ключи настроек | `torrent.engine` (по умолчанию `embedded`), `torrent.listenPort` (0), `torrent.portMapping` (true), scope DEVICE | `SettingsRepository.kt:145-147,233-235,472-473` |
| Экран | Секция «Торрент-движок»: выбор движка, поле порта 1…65535, переключатель проброса; для внешнего — адрес, авторизация, проверка, поиск в сети | `SettingsScreen.kt:378-420` |
| Конфиг сервиса | `memoryCacheCapacityBytes = 64 МиБ`, `diskCacheCapacityBytes = 2 ГиБ`, `listenPort` из настроек, `uploadMode = Unlimited`, `enablePortMapping` из настроек; остальное — умолчания | `EmbeddedEngineService.kt:51-56` |
| Выбор и сохранение порта | Свободный порт выбирается один раз и сохраняется в настройки | `AppContainer.kt:357-378` |
| Применение | Порт и проброс применяются после закрытия последней активной сессии и следующего открытия | `engine/embedded/README.md:8-10` |
| Кеш | Payload удаляется после закрытия последней сессии infohash и очищается перед стартом движка; квоты 64 МиБ / 2 ГиБ предварительные (Q3) | `engine/embedded/README.md:53-57`, `06-torrents.md:99` |
| Отдача | Во время активной сессии без лимита; после последней сессии движок останавливается | `06-torrents.md:99` |

Существующее исследование движка — [embedded-torrent-engine.md](embedded-torrent-engine.md) (A16); его раздел «Разведка nuvio-engine 2026-11-30» описывает API, но не параметры конфига.

### 3.2 Внешний TorrServer

Ветка `contributor/pq1-torrserver-settings` (commit `1feb7df`) добавляет вложенную страницу «Параметры TorrServer»:

- модель `TorrServerSettings` (`engine/torrserver/src/main/kotlin/app/plasmatv/engine/torrserver/TorrServerSettings.kt:16-45`): размер кеша, предзагрузка, упреждающее чтение, кеш на диске, путь сохранения, удалять кеш при закрытии, лимит соединений, лимиты загрузки и отдачи, отключить отдачу, режим ретрекеров;
- UI `TorrServerParamsPage` (`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerParams.kt:20-27,103-141`): группа «Кеш», stepper-строки, switches, поле пути; «Сеть», ретрекеры и сброс — по комментарию шаг 3;
- макет `docs/design/design/screens/settings-torrserver.html`: группы «Кеш» (размер кеша, предзагрузка, упреждающее чтение, кеш на диске, путь сохранения, удалять кеш при закрытии) и «Сеть» (лимит соединений, лимит загрузки, лимит отдачи, отключить отдачу, режим ретрекеров), кнопка «Сбросить к умолчаниям»;
- клиент `TorrServerSettingsClient` (`engine/torrserver/.../TorrServerSettingsClient.kt`): HTTP `POST /settings` с действиями `get`, `set`, `def`; сервер TorrServer применяет настройки сам, без перезапуска.

Макет существует только на этой ветке; в текущей ветке его нет. Телефонный экран `phone-settings-torrserver.html` в текущей ветке есть, но он про адрес, логин и пароль, не про параметры движка.

### 3.3 Можно ли переиспользовать модель и экран

| Элемент | Вывод | Основание |
| --- | --- | --- |
| Модель `TorrServerSettings` | **Нет** | Привязана к HTTP-полям TorrServer и хранит снимок ответа `raw` для полной записи объекта; параметры встроенного движка — локальный неизменяемый `NuvioEngineConfig`, читаемый при создании |
| Клиент `TorrServerSettingsClient` | **Нет** | Се��евой `POST /settings`; у встроенного движка нет HTTP API настроек, только локальная конфигурация |
| Компоненты экрана | **Да** | `StepperRow`, `SwitchRow`, `SettingField`, заголовки групп, тосты, `LoadState`, кнопка сброса — общие паттерны |
| Структура страницы | **Да, как образец** | Макет `settings-torrserver.html` — меню разделов слева, детали справа; для движка нужна своя группа и свои подписи |
| Значения TorrServer | **Частично** | См. таблицу соответствия ниже |

Соответствие параметров TorrServer и nuvio-engine:

| TorrServer | nuvio-engine | Замечание |
| --- | --- | --- |
| `CacheSize` (кеш в памяти) | `memoryCacheCapacityBytes` | Прямой аналог; в TorrServer это память, в движке — кеш проверенных кусков |
| `PreloadCache` (%) | `prepareStream(minimumContiguousBytes)` | Не п��оцент, а байты; Plasma сейчас предзагрузку не вызывает |
| `ReaderReadAHead` (%) | — | Readahead выводится из дискового кеша (`capacity/4`) |
| `UseDisk` | `storageMode` | Смысл обратный: TorrServer «использовать диск», движок «диск или память» |
| `TorrentsSavePath` | — | Путь задаёт приложение (`cacheDirectory`) |
| `RemoveCacheOnDrop` | — | В Plasma payload удаляется после последней сессии всегда |
| `ConnectionsLimit` | `torrentProfile` | Не точное число, а 35/120/200 |
| `DownloadRateLimit` | — | В движке нет лимита скачивания |
| `UploadRateLimit` | `uploadLimitBytesPerSecond` | Только при `uploadMode = Limited` |
| `DisableUpload` | `uploadMode = Disabled` | Прямой аналог |
| `RetrackersMode` | — | В движке нет |

## 4. Предложение

Ничего не реализовано; ниже предложение исследования, решение за владельцем. Решение владельца 2026-12-07 (раздел перед «Открытыми вопросами») его уточняет: дисковый кеш исключён, режим «только память» принят, кеш ограничен 128/256/512 МиБ.

### 4.1 Перенести в R1

| Настройка | Группа | Умолчание | Обоснование |
| --- | --- | --- | --- |
| Кеш в памяти | Кеш | 64 МиБ | Уже задан в коде, но не виден; на ТВ 2,4 ГБ RAM и Java-куче 192 МиБ память общая с плеером ([27-ui-performance.md](../27-ui-performance.md), [06-torrents.md](../06-torrents.md) Q3). Позволяет снизить при провалах памяти и поднять при запасе |
| Дисковый кеш | Кеш | 2 ГиБ | Квота предварительная (Q3). Пресеты достаточно понятны пользователю; значение меняет и read-ahead |
| Занято / очистить кеш | Кеш | — | Горячая операция `reclaimDiskCache`; уже есть статистика `diskCacheUsedBytes`/`diskCacheProtectedBytes` |
| Профиль раздачи | Сеть | Balanced | Прямой аналог Nuvio; влияет на старт и устойчивость на слабой сети |
| Отдача: выключена / без лимита / лимит | Сеть | Без лимита | Существующая политика — без лимита; выключатель полезен на мобильном интернете. Лимит — только если владелец хочет поле КБ/с |
| Порт и проброс портов | Сеть | Порт 0, проброс вкл | Уже есть (`SettingsScreen.kt:391-393`) |

Почему именно эти: они покрывают память, диск, сеть и отдачу, то есть все реальные ресурсы ТВ, и не требуют изменений движка. Всё это уже есть в API `v0.1.8-plasma.1`.

### 4.2 Отложить

| Настройка | Почему отложить |
| --- | --- |
| Режим хранения «только память» и его объём | Риск OOM на ТВ 2,4 ГБ; нужны замеры PSS, а не догадки |
| Предзагрузка `minimumContiguousBytes` | Дублирует буфер плеера; сначала замерить время до первого кадра |
| Таймаут неактивного потока (30 с) | Разумное умолчание; нужен только для отладки |
| Таймаут прогретой раздачи (60 с) | Влияет на фоновую загрузку; проверить поведение после сворачивания |
| Точное число соединений, лимит скачивания, readahead в процентах, режим ретрекеров | В API нет; потребуется менять форк, а выигрыш не доказан |
| TLS CA bundle | Служебный параметр, не для пользователя |

### 4.3 Группы экрана

Предлагается страница «Параметры движка» внутри раздела «Торрент-движок» (по образцу внешнего «Параметры TorrServer»), группы:

1. **Кеш** — кеш в памяти, дисковый кеш, занято/защищено, «Очистить кеш».
2. **Сеть** — порт, проброс портов, профиль раздачи, отдача (и лимит КБ/с при включении).
3. **Дополнительно** (свёрнуто) — таймаут неактивного потока, таймаут прогретой раздачи, режим хранения.

Пока показывать только параметры из 4.1; группа «Дополнительно» — после решения владельца.

### 4.4 Как применять

| Действие | Применение |
| --- | --- |
| Очистка кеша | Горячо, через `reclaimDiskCache`; во время воспроизведения недоступно (как в Nuvio) |
| Кеш, профиль, отдача, таймауты, режим хранения | Перезапуск сессии: конфиг читается только при создании движка. В Plasma движок останавливается после последней сессии, поэтому значение применится при следующем открытии; при активной сессии показать «применится после закрытия воспроизведения» (как сейчас для порта) |
| Порт и проброс | Уже так работает: после последней сессии и при следующем открытии |
| Показ занятости кеша | Горячо из статистики движка |

Альтернатива — явная кнопка «Перезапустить движок» после закрытия сессии; в R1 не нужна, если настройки применяются при следующем открытии.

## 5. Что не проверено

- Сборка и запуск: не собирались ни Plasma, ни движок, ни NuvioTV; настройки в UI не реализованы.
- Эмулятор и ТВ не использовались; влияние значений кеша и профиля на память и время до первого кадра не измерено.
- Поведение AAR `v0.1.8-plasma.1` проверено по исходникам тега, а не запуском: код `main` совпадает с тегом по diff, но бинарная сверка не проводилась.
- NuvioTV прочитан статически на одном commit; другие ветки и версии не проверялись.

## Решение владельца 2026-12-07

Владелец решил (запись в [реестре решений](../11-decisions.md#2026-12-07-владелец-настройки-встроенного-движка)):

1. Встроенный движок работает **только с кешем в оперативной памяти**; дисковый кеш исключён из-за износа флеш-памяти ТВ (дисковый кеш перезаписывает весь скачанный поток).
2. Объём кеша — выбор **128 / 256 / 512 МиБ**, по умолчанию **256 МиБ**.
3. Профиль раздачи — **Soft / Balanced / Fast**.
4. Отдача — **выключена или без лимита**; лимит КБ/с — позже.
5. **Таймауты** (неактивность потока, прогрев раздачи) — только в коде, без пунктов в интерфейсе.
6. **Изменения форка не нужны:** достаточно профилей раздачи.
7. Настройки движка — **отдельная страница «Параметры движка»**.
8. **«Буфер по времени» как в Nuvio** — в настройках плеера (раздел «Буфер», Media3), не в торрент-движке.

**Вопросы Q1–Q6 закрыты:** Q1 → выбор 128/256/512 МиБ; Q2 → только память; Q3 → выключена/без лимита, лимит позже; Q4 → отдельная страница; Q5 → изменения форка не нужны; Q6 → новых указаний нет, действует текущая область DEVICE (порт и проброс уже DEVICE).

**Следствия для реализации (чтение исследования, не часть решения):**

- В API nuvio-engine это `storageMode = Memory`; `diskCacheCapacityBytes` в этом режиме не используется — дисковый кеш и так получает ёмкость 0 (`libtorrent_backend.cpp:943-946`).
- Выбор 128/256/512 МиБ естественно ложится на `memoryStorageCapacityBytes` (его умолчание уже 256 МиБ); кеш проверенных кусков `memoryCacheCapacityBytes` (64 МиБ) остаётся отдельным потребителем RAM. Точное распределение между ними — вопрос реализации.
- Состояние сессии (resume, DHT, выбранный порт) по-прежнему хранится в `dataDirectory` небольшими файлами: решение исключает дисковый кеш потока, а не любые файлы на диске.
- Риск OOM, отмеченный в 4.2 для режима памяти, остаётся до замеров на ТВ 2,4 ГБ; решение его не отменяет, проверка — в A16/A02.
- Все поля конфига читаются при создании движка: смена объёма, профиля и режима отдачи применяется после перезапуска сессии.

## Открытые вопросы

Нет: Q1–Q6 закрыты решением владельца 2026-12-07 (раздел выше).
