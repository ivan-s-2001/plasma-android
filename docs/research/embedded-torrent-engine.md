# Встроенный торрент-движок: сравнение вариантов (A16)

> **Цель:** сравнить реальные варианты встроенного торрент-движка для Android TV и подготовить выбор владельца для A16.
> **Статус:** черновик для решения владельца
> **Обновлено:** 2026-11-30 · **Решения:** 2026-11-16, 2026-11-23, 2026-11-30
> **Связанные:** [торренты](../06-torrents.md), [архитектура](../04-architecture.md), [решения](../11-decisions.md), [TorrStream](../16-reference-torrstream.md), [дорожная карта](../10-roadmap.md), [производительность UI](../27-ui-performance.md)

Исследование 2026-11-30, задача [A16-research](../agents/tasks/A16-research.md). Код не писался, сторонние бинарники не скачивались и не запускались. Источники — исходники на GitHub (закреплённые commit), метаданные релизов (имена и размеры файлов через GitHub API, Maven Central `HEAD`) и веб-поиск. Числа без источника помечены «оценка». Выбор движка остаётся за владельцем ([решение 2026-11-16](../11-decisions.md#решения), Q6 реестра).

## Коротко

- **Дополнение 2026-11-30:** владелец выбрал основным кандидатом nuvio-engine ([решение](../11-decisions.md#2026-11-30-владелец-состав-r1)); проверка готовой сборки, размера, API и рисков — [Разведка nuvio-engine 2026-11-30](#разведка-nuvio-engine-2026-11-30). Остальные разделы описывают состояние до решения.
- **Nuvio уже прошёл наш путь.** С апреля по сентябрь 2026 NuvioTV встраивал TorrServer отдельным процессом (`libtorrserver.so` в `jniLibs`). 2026-09-28 его заменили собственным движком [nuvio-engine](https://github.com/NuvioMedia/nuvio-engine/tree/371c9fa4f57cd8f025f3fec69d609fb44fee41c6): C++20 поверх libtorrent 2.0.12 с 12 патчами, планировщик кусков под воспроизведение, HTTP-сервер на loopback с Range. Лицензия GPL-3.0-or-later. Подробнее — в разделе [Nuvio](#nuvio).
- **TorrServer встраивается двумя готовыми путями.** Первый — исполняемый файл в `nativeLibraryDir`, его используют NuvioTV до 2026-09, Lumera и Kinotrek-TV. Второй — пакет `server/mobile/torrserverkit` для `gomobile bind` в самом TorrServer, сейчас upstream собирает из него только iOS. Оба пути сохраняют HTTP API MatriX, поэтому адаптер `engine:torrserver` и contract tests A03 подходят без изменений.
- **Официальный бинарник TorrServer тяжёлый:** `TorrServer-android-arm64` MatriX.152 весит 64,8 МБ без сжатия. Своя сборка без веб-интерфейса у Kinotrek-TV весит 25,4 МБ. Наш release на 2026-11-17 — 17 МБ (arm64) ([решения](../11-decisions.md)).
- **libtorrent4j, альтернатива из решения 2026-11-16, заморожен:** последний commit 2026-02-07, мост для стриминга нужно писать самим. Живой аналог — jlibtorrent от FrostWire: релиз 2.1.3.0 вышел 2026-11-28. Но стриминг (deadline кусков, HTTP с Range, вытеснение кеша) тоже остаётся на нас. Именно эту работу Nuvio уже сделал в nuvio-engine.
- **rqbit** (Rust, Apache-2.0) умеет отдавать HTTP-поток с Range и используется в Android TV-приложениях. При этом он хранит куски только на диске: RAM-хранилище пока лишь предложено ([issue #778](https://github.com/ikatson/rqbit/issues/778)). Мост JNI/uniffi, тулчейн Rust и кросс-сборка тоже за нами.
- **Рекомендация (не решение).** Основной вариант — TorrServer MatriX, собранный из исходников отдельным процессом, через существующий адаптер. Запасной — nuvio-engine, тоже собранный из исходников, вместо libtorrent4j. Прототип сравнивает их на одних раздачах ([план](#план-прототипа-a16)).
- **Устройства владельца на 2026-11-22 работают с ABI armeabi-v7a** при 2,4 ГБ RAM ([профиль](../27-ui-performance.md#локальный-профиль-устройства-владельца)). Поэтому 32-битная сборка движка обязательна, и замеры на ARMv7 обязательны. ABI Google TV, 4K HDR → A02, не проверено.

## Исходные условия

| Условие | Факт | Источник |
| --- | --- | --- |
| Контракт | `TorrentEngine.open(locator)` → `TorrentSession`: `awaitMetadata`, `prepare(fileId)` → `StreamHandle(uri, size, mime, headers)`, `stats()`, идемпотентный `close()` | `core/model/src/main/kotlin/app/plasmatv/core/model/torrent/TorrentEngine.kt`, [архитектура](../04-architecture.md) |
| Плеер | Читает `StreamHandle.uri` через `DefaultHttpDataSource` с заголовками, Range-запросы к HTTP | [архитектура](../04-architecture.md) |
| Внешний адаптер | `TorrServerEngine` принимает только `MatriX…` (Silo — `UnsupportedVersion`), владеет торрентами через `save_to_db=false` | `engine/torrserver/src/main/kotlin/app/plasmatv/engine/torrserver/TorrServerEngine.kt` |
| SDK | `minSdk 28`, `targetSdk 37` | `app-tv/build.gradle.kts` |
| ABI release | arm64-v8a, armeabi-v7a, universal; x86/x86_64 только debug | [решения](../11-decisions.md) |
| Эмулятор | `tv34` — Android TV API 34, **x86** | [производительность UI](../27-ui-performance.md#локальный-профиль-устройства-владельца) |
| ТВ владельца (измерено) | Google TV, 4K HDR / Google TV, 4K HDR: Android 14, MT9689/MT5896, Mali-G52, **ABI armeabi-v7a**, 2,4 ГБ RAM, Java-куча 192 МиБ | [производительность UI](../27-ui-performance.md#локальный-профиль-устройства-владельца) |
| Запуск исполняемых файлов | Приложения с targetSdk ≥ 29 не могут вызывать `exec()` для файлов в своём домашнем каталоге (W^X). Обходной путь — упаковать программу как `lib*.so` и запускать из `nativeLibraryDir` | [Android 10 behavior changes: «Removed execute permission for app home directory»](https://developer.android.com/about/versions/10/behavior-changes-10), [Qt Interest, 2020-12](https://lists.qt-project.org/pipermail/interest/2020-December/036104.html), [run native binary on android, 2025](https://u1f383.github.io/android/2025/06/15/run-native-binary-on-android.html) |
| Запрет | Не скачивать исполняемый движок при первом запуске, не требовать Termux или отдельный APK | [торренты](../06-torrents.md#встроенный-движок-r1-этап-r1e) |

## Варианты

### 1. TorrServer (Go) отдельным процессом

**Как устроено у других.** TorrServe ([YouROK/TorrServe](https://github.com/YouROK/TorrServe/tree/6b2f8d40230ec06b738d7fa070726a43e069ae2a), GPL-3.0) скачивает бинарник в `filesDir` и запускает его через shell с `GODEBUG=madvdontneed=1`. Это работает только потому, что у TorrServe `targetSdkVersion 28` ([`ServerFile.kt`](https://github.com/YouROK/TorrServe/blob/6b2f8d40230ec06b738d7fa070726a43e069ae2a/app/src/main/java/ru/yourok/torrserve/server/local/ServerFile.kt), [`app/build.gradle`](https://github.com/YouROK/TorrServe/blob/6b2f8d40230ec06b738d7fa070726a43e069ae2a/app/build.gradle)). TorrStream устроен так же ([референс](../16-reference-torrstream.md#что-не-берём)). Нам этот путь не подходит.

Рабочий путь при targetSdk ≥ 29 — исполняемый файл под именем `libtorrserver.so` в `jniLibs/<abi>/` с `useLegacyPackaging = true`, запуск из `applicationInfo.nativeLibraryDir`:

- **NuvioTV до 2026-09-26** (targetSdk 36): [`TorrServerBinary.kt`](https://github.com/NuvioMedia/NuvioTV/blob/d8c500175b08e0a1a3fd8da9fc9f4bfe89ff4c96/app/src/main/java/com/nuvio/tv/core/torrent/TorrServerBinary.kt) запускает файл через `ProcessBuilder` с `--port`, проверяет готовность HTTP-запросом к `http://127.0.0.1:<port>`, убивает осиротевший процесс от прошлой сессии и через 3 с вызывает `destroyForcibly`. Размеры `libtorrserver.so`: arm64 41,7 МБ, armv7 41,5 МБ ([дерево](https://github.com/NuvioMedia/NuvioTV/tree/d8c500175b08e0a1a3fd8da9fc9f4bfe89ff4c96/app/src/main/jniLibs)).
- **Lumera** (GPL-3.0): `libtorrserver.so` arm64 75,0 МБ, armv7 73,6 МБ ([commit `2e3c107`](https://github.com/LumeraD3v/Lumera/tree/2e3c1074aea6aedadfe46ca9d3e0de4dc941b5b3/app/src/main/jniLibs)).
- **Kinotrek-TV** (LICENSE не определена GitHub — код не заимствовать, только идеи): [`engine/build.sh`](https://github.com/dncdante911/Kinotrek-TV/blob/6f0d56d041a5ebb813828349139c57fb68d638e2/engine/build.sh) собирает тег MatriX из исходников с NDK API 28, `-tags=nosqlite,nomsgpack`, `-buildmode=pie` и `max-page-size=16384`, обнуляет шаблоны веб-интерфейса. Собственный `main` в [`engine/runner/main.go`](https://github.com/dncdante911/Kinotrek-TV/blob/6f0d56d041a5ebb813828349139c57fb68d638e2/engine/runner/main.go) слушает только 127.0.0.1, печатает `READY <version>` и завершается при закрытии stdin, то есть после смерти процесса приложения. Итог: arm64 25,4 МБ.

**Upstream.** [YouROK/TorrServer](https://github.com/YouROK/TorrServer/tree/cfefc6c99699471d96d781fe3a3e30f300fc56a5) — GPL-3.0, 3,3 тыс. звёзд, релизы MatriX.151 (2026-11-20) и MatriX.152 (2026-11-27, commit `cfefc6c`). Ветка **Silo** — переписывание с нуля; в её README сказано: «Ранняя разработка. Ничего не работает… Не используйте» ([README silo](https://github.com/YouROK/TorrServer/blob/silo/README.md)). Значит, MatriX остаётся рабочей линией, но в будущем её может сменить Silo с другим API.

Движок — форк anacrolix/torrent: в `server/go.mod` прописано `anacrolix/torrent v1.59.1 => tsynik/torrent v1.2.34` (MPL-2.0), Go 1.25.7 ([go.mod](https://github.com/YouROK/TorrServer/blob/cfefc6c99699471d96d781fe3a3e30f300fc56a5/server/go.mod)). Память: кеш по умолчанию `CacheSize` 64 МБ, `ConnectionsLimit` 25, `ReaderReadAHead` 5–100 %, `UseDisk` ([btsets.go](https://github.com/YouROK/TorrServer/blob/cfefc6c99699471d96d781fe3a3e30f300fc56a5/server/settings/btsets.go)). Адрес задаётся флагом `-i/--ip`; без него сервер слушает все интерфейсы ([cmd/main.go](https://github.com/YouROK/TorrServer/blob/cfefc6c99699471d96d781fe3a3e30f300fc56a5/server/cmd/main.go)).

**Сборка.** Android-часть [`build-all.sh`](https://github.com/YouROK/TorrServer/blob/cfefc6c99699471d96d781fe3a3e30f300fc56a5/build-all.sh) собирает с `CGO_ENABLED=1` и clang из NDK 27.0.12077973 для API 21. Путь к NDK зашит на машину автора (`/Users/yourok/...`). К релизу MatriX.152 нет `SHA256SUMS`, в отличие от Silo.3. Для нас нужен свой воспроизводимый скрипт: закреплённые тег, Go и NDK, `-trimpath` и проверка хешей.

**Размер.** Официальные файлы MatriX.152 без сжатия: android-arm64 64,8 МБ, android-arm7 64,3 МБ, android-386 64,1 МБ ([релиз](https://github.com/YouROK/TorrServer/releases/tag/MatriX.152)). С `useLegacyPackaging` файл хранится в APK сжатым и распаковывается при установке. Прирост APK оценивается в 10–30 МБ на ABI; верхняя граница — официальная сборка, нижняя — урезанная. Это оценка, замер — в прототипе.

### 2. TorrServer или anacrolix через gomobile (в процессе приложения)

В TorrServer есть вложенный модуль [`server/mobile/torrserverkit`](https://github.com/YouROK/TorrServer/blob/cfefc6c99699471d96d781fe3a3e30f300fc56a5/server/mobile/torrserverkit/torrserverkit.go) с функциями `StartServer(port, dataDir)`, `StopServer()` и `IsRunning()` для `gomobile bind`. Он появился 2026-09-03 вместе с iOS-сборкой ([`build-ios.sh`](https://github.com/YouROK/TorrServer/blob/cfefc6c99699471d96d781fe3a3e30f300fc56a5/build-ios.sh), релизный `TorrServer-ios-TorrServerKit.xcframework.zip` 75,4 МБ). Android AAR upstream не публикует — собирать самим (`gomobile bind -target=android`).

Внутри тот же HTTP-сервер, что и в варианте 1, поэтому адаптер `engine:torrserver` подходит. При чтении кода (не проверено запуском) видны две особенности:

- `StartServer` проверяет, свободен ли порт на `127.0.0.1`, но `IPs` не задаёт. По справке флага `--ip` пустое значение означает все интерфейсы. Для локального движка нужна своя обёртка.
- `torrserverkit/go.mod` заменяет движок на `tsynik/torrent v1.2.31`, а `server/go.mod` — на `v1.2.34`. Версии расходятся.

Особенности gomobile:

- **В процессе приложения.** Паника Go или нехватка памяти роняет и UI, и плеер. Изоляция возможна только через отдельный `android:process` у сервиса, но тогда смысл AAR по сравнению с вариантом 1 почти теряется.
- **Один Go-runtime на приложение.** Два AAR от gomobile в одном APK конфликтуют из-за `libgojni.so`, и рекомендуемый выход — связывать всё одной сборкой ([golang/go#35744](https://golang.org/issue/35744), [golang-nuts](https://groups.google.com/g/golang-nuts/c/vG8QB6tIqw4)). Если появится второй Go-компонент (например, Usenet или плагины), его придётся собирать вместе с движком.
- **anacrolix/torrent напрямую** ([upstream](https://github.com/anacrolix/torrent/tree/01a9bdc3d896bd11e6a9b39fc3896a80c5c49e4f), MPL-2.0, v1.64.0 от 2026-11-30, очень активен; HTTP-обёртка [anacrolix/confluence](https://github.com/anacrolix/confluence), MPL-2.0). Это свой Go-мост и свой HTTP — та же работа, которую TorrServer уже сделал поверх форка. Отдельно имеет смысл, только если TorrServer откажет ([торренты](../06-torrents.md#встроенный-движок-r1-этап-r1e)).

### 3. libtorrent (C++) через libtorrent4j или jlibtorrent

| | [libtorrent4j](https://github.com/aldenml/libtorrent4j/tree/da7d2403f06a0939bc2c51a88e67a6c4a85512ef) | [frostwire-jlibtorrent](https://github.com/frostwire/frostwire-jlibtorrent/tree/7244c7f4f5d9e3a0e1dc2ee47cd5b2b605256445) |
| --- | --- | --- |
| Лицензия обёртки | MIT ([LICENSE.md](https://github.com/aldenml/libtorrent4j/blob/da7d2403f06a0939bc2c51a88e67a6c4a85512ef/LICENSE.md)) | MIT |
| libtorrent | master (submodule), OpenSSL 3.5.5, Boost 1.90, NDK r29, Android API ≥ 28 ([changelog](https://github.com/aldenml/libtorrent4j/blob/da7d2403f06a0939bc2c51a88e67a6c4a85512ef/changelog.txt)) | `RC_2_1` после v2.1.3 ([релиз 2.1.3.0](https://github.com/frostwire/frostwire-jlibtorrent/releases/tag/release/2.1.3.0)) |
| Последний релиз | 2.1.0-39, 2026-02-07; с 2026-03-01 нет commit | 2.1.3.0, 2026-11-28 |
| Native-артефакт на ABI | arm64 6,2 МБ, arm 5,4 МБ (jar на Maven Central, сжатые) | arm64 6,2 МБ, arm 5,3 МБ (jar релиза, сжатые) |
| 16 КБ страницы | не проверено | `-Wl,--max-page-size=16384` ([ANDROID_16KB_PAGE_SIZE.md](https://github.com/frostwire/frostwire-jlibtorrent/blob/7244c7f4f5d9e3a0e1dc2ee47cd5b2b605256445/ANDROID_16KB_PAGE_SIZE.md)) |

Сам libtorrent распространяется по BSD-3 ([arvidn/libtorrent](https://github.com/arvidn/libtorrent), v2.1.3 и v2.0.16 вышли 2026-11-23). Для стриминга в библиотеке есть приоритеты и `set_piece_deadline`, но HTTP-сервер с Range, ожидание кусков, вытеснение кеша и политику seek надо писать самим.

Референс такого моста — LibreTorrent ([GPL-3.0](https://github.com/proninyaroslav/libretorrent/tree/0dffe565ba94fff38e0eea4a326d01d38678d8fd)): `TorrentStreamServer`, `TorrentInputStream` и `TorrentStream` поверх libtorrent4j 2.1.0-38. Подход [TorrentStream-Android](https://github.com/se-bastiaan/TorrentStream-Android) на jlibtorrent заброшен: архив с 2022 года.

Риск для 32-битных ТВ: в libtorrent 2.0 дисковый ввод-вывод по умолчанию построен на mmap. По документации mmap доступен на 64-битных POSIX, а на 32-битных используется простой однопоточный fopen-backend ([features-ref](https://libtorrent.org/features-ref.html), [wiki: memory mapped I/O](https://www.github.com/arvidn/libtorrent/wiki/memory-mapped-I-O)). Поведение на armeabi-v7a → замер; на ТВ → A02, не проверено.

### 4. rqbit / librqbit (Rust)

[ikatson/rqbit](https://github.com/ikatson/rqbit/tree/f23bacdddcc5318caa813418b8eb1b1d7307faaa) — Apache-2.0, 2 тыс. звёзд, v9.1.0 от 2026-10-29. Встроенный HTTP API отдаёт `GET /torrents/{id_or_infohash}/stream/{file_idx}` с `Accept-Ranges` и ответом 206 ([handlers/mod.rs](https://github.com/ikatson/rqbit/blob/f23bacdddcc5318caa813418b8eb1b1d7307faaa/crates/librqbit/src/http_api/handlers/mod.rs), [streaming.rs](https://github.com/ikatson/rqbit/blob/f23bacdddcc5318caa813418b8eb1b1d7307faaa/crates/librqbit/src/http_api/handlers/streaming.rs)). По словам автора, rqbit полностью работает на Android ([issue #518](https://github.com/ikatson/rqbit/issues/518)). Есть встраивание в Android TV с патчем RAM-хранилища поверх 9.1.0 — это ещё не upstream ([issue #778](https://github.com/ikatson/rqbit/issues/778)).

Для нас это означает: свой JNI- или uniffi-мост, Rust-тулчейн с `cargo-ndk` для четырёх ABI, свой API-адаптер вместо `engine:torrserver`. Официальной Android-сборки нет. Размер: CLI `rqbit-linux-arm64` весит 25,8 МБ, `rqbit-linux-arm-v7` — 21,6 МБ ([релиз](https://github.com/ikatson/rqbit/releases/tag/v9.1.0)). Библиотека без веб-интерфейса будет меньше (оценка).

### 5. Nuvio

См. [раздел ниже](#nuvio): nuvio-engine.

### 6. Прочие референсы

- **Stremio.** Официальный потоковый сервер `server.js` закрыт. Открытая замена [stremio-server-go](https://pkg.go.dev/github.com/M0Rf30/stremio-server-go) построена на anacrolix/torrent и собирается под android/arm64 с `CGO_ENABLED=0`. Совместимость со Stremio не требуется. Архитектурный урок тот же: локальный HTTP-сервер плюс клиент.
- **Flutter-обёртки TorrServer:** VyseTV `packages/torrserver_flutter` (FFI к своей `go-shim`), AnymeX и Dartotsu (iOS через TorrServerKit). Найдены поиском кода; лицензии не проверялись, не заимствовать.

## Nuvio

Проверены [NuvioMedia/NuvioTV](https://github.com/NuvioMedia/NuvioTV/tree/0398a480f866893addd677471a4c5d8f979b03f9) (GPL-3.0, ветка `dev`, commit `0398a48` от 2026-11-30) и [NuvioMedia/nuvio-engine](https://github.com/NuvioMedia/nuvio-engine/tree/371c9fa4f57cd8f025f3fec69d609fb44fee41c6) (GPL-3.0-or-later, тег `v0.1.7` = commit `371c9fa` от 2026-11-26).

**История.**
- 2026-04-05: «Replaced old version with new TorrServer» (`3ab8af4b7a`).
- 2026-04-06: укрепление запуска, `setExecutable` (`21a4e2ce1c`).
- 2026-09-26: замена движка в [`76c05ed`](https://github.com/NuvioMedia/NuvioTV/commit/76c05edd32d8dc83b55f72e5937080842c6cff9e), PR [#3725](https://github.com/NuvioMedia/NuvioTV/pull/3725) влит 2026-09-28. Удалены `TorrServerApi.kt`, `TorrServerBinary.kt` и `jniLibs/*/libtorrserver.so` для четырёх ABI. Добавлены `lib-nuvio-engine-android-0.1.2.aar`, профили и управление кешем.
- Описание PR: «the same torrent engine used by the Nuvio mobile app… Tested torrent playback on Google TV Streamer». Причин отказа от TorrServer, кроме общего движка с мобильной версией, PR не называет.

**Что встроено сейчас.** Файл `app/libs/lib-nuvio-engine-android-0.1.7.aar` (16,5 МБ, четыре ABI) — тот же, что в [NuvioMobile](https://github.com/NuvioMedia/NuvioMobile/tree/322f59447e1df6e18a2c6992ac601a1da946ce40/composeApp/libs). AAR лежит в репозитории готовым артефактом. Исходники и рецепт — в nuvio-engine.

| Аспект | Факт | Файл |
| --- | --- | --- |
| Ядро | C++20, libtorrent 2.0.12 (commit `740a0b9a`), Boost 1.86.0 по SHA-256, OpenSSL 3.5.7 статически; README: «not yet considered production-ready» | [README](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/README.md), [Dependencies.cmake](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/cmake/Dependencies.cmake), [THIRD_PARTY_NOTICES](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/THIRD_PARTY_NOTICES.md) |
| Патчи libtorrent | 12 файлов `libtorrent-2.0.12-nuvio-*.patch`: streaming-stall, top-priority-first, urgent-hedge, evict-pieces, piece-storage, metadata-pipeline, request-queue-limit и др. | [cmake/patches](https://github.com/NuvioMedia/nuvio-engine/tree/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/cmake/patches) |
| Планирование | Окно спроса и план удержания; `set_piece_deadline`/`reset_piece_deadline` по порядку кусков | `src/scheduler/*`, [libtorrent_stream_bridge.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/torrent/libtorrent_stream_bridge.cpp) |
| Хранение | Диск с квотой и вытеснением или память (`memory_disk_io`, `memory_piece_store`) | `src/storage/*`, `src/torrent/memory_disk_io.cpp` |
| HTTP | Свой сервер: `bind` на `INADDR_LOOPBACK`, URL `http://127.0.0.1:<port>/stream/<stream_id>`, Range | [loopback_server.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/http/loopback_server.cpp), [engine_runtime.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/core/engine_runtime.cpp) |
| Kotlin API | `addMagnet`, `addTorrent(ByteArray)`, `files`, `prepareStream(torrentId, fileIndex, filenameHint, minimumContiguousBytes ≤ 64 MiB)` → `NuvioStream(id, url, fileIndex, fileSize)`, `currentStreamStats`, `stopStream`, `removeTorrent`, `reclaimDiskCache`, `shutdown` | [NuvioEngine.kt](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/platform/android/engine/src/main/kotlin/com/nuvio/engine/NuvioEngine.kt) |
| Android-сборка | `minSdk 24`, `compileSdk 36`, NDK 29.0.14206865, ABI armeabi-v7a/arm64-v8a/x86/x86_64, `c++_static`; лицензии кладутся в `META-INF` AAR; есть `verify-android-aar.sh`, `create-deterministic-zip.py` | [engine/build.gradle.kts](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/platform/android/engine/build.gradle.kts), `scripts/` |
| Релизы | v0.1.3 (2026-09-27) … v0.1.7 (2026-11-26); 28 звёзд | [releases](https://github.com/NuvioMedia/nuvio-engine/releases) |
| Использование в TV | Движок в процессе приложения (`@Singleton TorrentService`); память под RAM-режим — 1/8 RAM в пределах 128–512 МиБ, на low-RAM устройствах 128 МиБ; foreground-сервис `mediaPlayback` только для внешнего плеера | [TorrentService.kt](https://github.com/NuvioMedia/NuvioTV/blob/0398a480f866893addd677471a4c5d8f979b03f9/app/src/main/java/com/nuvio/tv/core/torrent/TorrentService.kt), [TorrentEngineConfig.kt](https://github.com/NuvioMedia/NuvioTV/blob/0398a480f866893addd677471a4c5d8f979b03f9/app/src/main/java/com/nuvio/tv/core/torrent/TorrentEngineConfig.kt), [AndroidManifest.xml](https://github.com/NuvioMedia/NuvioTV/blob/0398a480f866893addd677471a4c5d8f979b03f9/app/src/main/AndroidManifest.xml) |
| Плеер | В 2026-09 loopback-потоки не от TorrServer направлены в `OkHttpDataSource` (`0cdd7781e8`) | история NuvioTV |

Соответствие нашему контракту: `open` → `addMagnet`/`addTorrent`; `awaitMetadata` → `files` (ID файла — индекс движка); `prepare` → `prepareStream` → `StreamHandle(url)`; `stats` → `currentStreamStats`; `close` → `stopStream` + `removeTorrent`. Нужен новый адаптер `engine:nuvio` (оценка: размер как у `TorrServerEngine`). Contract tests A03 переиспользуются как набор сценариев.

## Сравнение

Варианты: **1** — TorrServer отдельным процессом; **2** — TorrServer через gomobile в процессе; **3** — libtorrent (jlibtorrent или libtorrent4j) со своим мостом; **4** — rqbit; **5** — nuvio-engine.

| Критерий | 1. TorrServer, процесс | 2. TorrServer, gomobile | 3. libtorrent + свой мост | 4. rqbit | 5. nuvio-engine |
| --- | --- | --- | --- | --- | --- |
| Лицензия, GPLv3 | GPL-3.0; форк anacrolix MPL-2.0 — совместимо | то же | MIT + BSD-3 + OpenSSL Apache-2.0 — совместимо | Apache-2.0 — совместимо с GPLv3 | GPL-3.0-or-later; libtorrent BSD-3, Boost BSL, OpenSSL Apache-2.0 |
| Прирост APK на ABI (arm64 / v7) | Официальный файл 64,8 / 64,3 МБ без сжатия; своя урезанная сборка ≈25 МБ (Kinotrek); в APK сжато, оценка +10–30 МБ | Сопоставимо с 1 без веб-интерфейса, оценка +10–25 МБ | jar 6,2 / 5,3–5,4 МБ + свой код, оценка +6–8 МБ | Нет Android-артефакта; CLI 25,8 / 21,6 МБ, библиотека меньше, оценка +8–15 МБ | AAR 16,5 МБ на 4 ABI; прежняя оценка +4–6 МБ на ABI заменена [расчётом](#размер): +7,6 МБ (v7a) / +11,1 МБ (arm64) без сжатия |
| RAM/CPU при 4K | Кеш 64 МБ по умолчанию плюс Go-runtime и GC в отдельном процессе; на ТВ не измерено | То же, но в куче процесса приложения (native) | Зависит от своего моста; mmap libtorrent 2.0 на 32 бит — риск | Только диск (RAM — патч вне upstream) | RAM-режим 128–512 МиБ по конфигу Nuvio; на ТВ не измерено |
| Sequential / приоритет у seek | Readahead и preload TorrServer, проверено во внешнем режиме R1 | то же | Писать самим (`set_piece_deadline`), референс LibreTorrent | Очередь кусков от текущей позиции каждого потока, `start_seek` ([streaming.rs](https://github.com/ikatson/rqbit/blob/f23bacdddcc5318caa813418b8eb1b1d7307faaa/crates/librqbit/src/torrent_state/streaming.rs)); глубина не проверялась | Окно спроса + deadline + патчи (urgent-hedge, top-priority-first) |
| Range для Media3 | Есть (`/stream`, текущий адаптер) | Есть | Писать HTTP-сервер или свой `DataSource` | Есть (`206`) | Есть (loopback) |
| Seek в середину | Работает во внешнем режиме; на ТВ → A02 | то же | По качеству своего кода | Есть, на ТВ не проверено | Заявлено и протестировано на Google TV Streamer (PR Nuvio); у нас не проверено |
| Magnet и .torrent | Да (текущий адаптер: `add` / `upload`) | Да | Да | Да | `addMagnet` / `addTorrent` |
| DHT/PEX/трекеры | anacrolix: DHT, PEX, трекеры; настройки DHT/PEX/UPnP в `/settings` | то же | libtorrent: полный набор | DHT, трекеры, LSD | libtorrent: полный набор |
| Сворачивание и смерть процесса | Отдельный PID: падение движка не роняет UI. Нужны: следить за дочерним процессом, убивать сироту, выходить при закрытии stdin (идея Kinotrek), привязать к foreground-сервису на время просмотра | Падение = падение приложения; изоляция только через `android:process` | В процессе (JNI); изоляция — свой сервис в отдельном процессе | В процессе (JNI) | В процессе (JNI) у Nuvio; изоляция — свой сервис в отдельном процессе |
| Воспроизводимая сборка | Go + NDK, тег закреплён; upstream-скрипт не воспроизводим (путь к NDK автора, нет SHA256SUMS у MatriX) → свой скрипт | Go + gomobile + NDK; рассинхрон replace в go.mod | CMake/SWIG/Boost/OpenSSL у обёртки или готовые jar из Maven | Rust + cargo-ndk, свой мост | CMake + NDK 29 + OpenSSL из исходников по SHA-256, детерминированный zip; тяжёлая, но описанная сборка |
| Сопровождаемость (2026) | Высокая активность: MatriX.151/152 в ноябре; переход на Silo — риск смены API | то же; torrserverkit с 2026-09 | libtorrent4j: нет commit с 2026-02; jlibtorrent: релиз 2026-11-28 | Релиз 2026-10, commit 2026-11-03 | Релизы каждые 1–4 недели, проект «under active development», 28 звёзд, одна команда |
| Совместимость с `TorrentEngine` | **Полная:** тот же `engine:torrserver`, тот же `probe()` MatriX | Полная (тот же HTTP) | Новый адаптер плюс мост | Новый адаптер (HTTP API rqbit) | Новый адаптер, API близок к контракту |
| Риски | Размер APK; Go GC на 2,4 ГБ ТВ; запуск `lib*.so` как программы при targetSdk 37 — только по чужому опыту (Nuvio targetSdk 36); смена API на Silo | Одно-Go-runtime ограничение; падения в процессе | Объём своей разработки | Нет Android-зрелости в upstream, только диск | Незрелость API, зависимость от 12 патчей Nuvio, падения native в процессе |
| Безопасность (localhost) | Нужен `--ip 127.0.0.1` (по умолчанию все интерфейсы), выбор свободного порта; веб-интерфейс и API `/settings` открыты локально | Надо задать `IPs` в своей обёртке | Свой сервер — своя ответственность | Свой bind на 127.0.0.1 | `INADDR_LOOPBACK` в коде; URL по `stream_id` |

## Рекомендация

Решение — за владельцем. Ниже — предложение исследования.

**Основной: вариант 1 — TorrServer MatriX из исходников, отдельный процесс `libtorrserver.so`.**
- Сохраняет решение 2026-11-16 («первым проверить встраивание TorrServer») и одинаковое поведение встроенного и внешнего пути. `engine:torrserver`, contract tests A03, логика владения торрентами, UI статистики и экран настроек сервера переиспользуются без изменений.
- Отдельный процесс изолирует падения и нехватку памяти Go от UI и плеера и отвечает на Q3 архитектуры (вынос в процесс).
- Путь испытан на Android TV у Nuvio (полгода), Lumera и Kinotrek-TV.
- Условия:
  - своя воспроизводимая сборка: закреплённый тег MatriX, Go, NDK, `-trimpath`, `max-page-size=16384`, отключённый веб-интерфейс, SHA-256 артефактов, LICENSE и notices;
  - `--ip 127.0.0.1`;
  - сторожевой механизм дочернего процесса;
  - замер на ТВ.

**Запасной: вариант 5 — nuvio-engine из исходников (тег `v0.1.7` или новее).**
- Это единственный найденный готовый мост libtorrent для стриминга на Android TV: deadline-планировщик, вытеснение кеша, loopback с Range, четыре ABI, notices в AAR, лицензия GPL совместима с нашей.
- По сравнению с libtorrent4j из решения 2026-11-16 он закрывает самую дорогую часть («streaming bridge и политика кеша»), а libtorrent4j к тому же не развивается с 2026-02.
- Цена: незрелый API, нужен свой адаптер, движок работает в процессе приложения. При необходимости изоляции — сервис в `android:process`.

**Когда выбор переворачивается.**
- На ARMv7 TorrServer не укладывается в критерии памяти или размера, а nuvio-engine укладывается → основным становится 5.
- Ни один из двух не проходит → jlibtorrent со своим мостом (идеи LibreTorrent). rqbit — только если владелец готов к Rust-тулчейну.

## План прототипа A16

Прототип — отдельная ветка с `debug`-флагом «встроенный движок». Production не начинать до решения владельца ([дорожная карта](../10-roadmap.md)). Один набор измерений для веток A (вариант 1) и B (вариант 5); база — внешний TorrServer той же версии MatriX в LAN.

1. **Сборка и происхождение.** Скрипт сборки A (Go + NDK) и B (CMake + NDK) из закреплённых commit, четыре ABI, хеши артефактов, notices. Проверить 16 КБ выравнивание (`zipalign -c -P 16`, `llvm-readelf -l`). Пересобрать дважды и сравнить хеши (воспроизводимость).
2. **Размер.** `apkanalyzer` или размер файла release APK для arm64-v8a, armeabi-v7a и universal до и после; размер установки (`dumpsys package`, `du` по `nativeLibraryDir`).
3. **Контракт.** Contract tests A03 (open/metadata/prepare/Range/seek/close/ошибки/отмена) против встроенного движка; для B — новый адаптер под тот же набор сценариев.
4. **Эмулятор `tv34` (x86).** Проверки:
   - запуск и остановка;
   - `ss -ltn` или `netstat` в shell: порт только на 127.0.0.1;
   - `am kill` и force-stop → нет сироты (`ps -A`), повторный старт;
   - фон/передний план с foreground-сервисом;
   - смена файла и серии;
   - отмена `prepare`;
   - PSS процесса движка и приложения (`dumpsys meminfo`), CPU (`top -H`) на 4K-раздаче.

   Сеть и CPU эмулятора не равны ТВ: время только относительно базы.
5. **ARMv7 до A02.** Если доступен ТВ владельца с armeabi-v7a (Google TV, 4K HDR или Google TV, 4K HDR), повторить пункт 4 там. Это аппаратная проверка, но не Google TV, 4K HDR.
6. **Google TV, 4K HDR (A02, → A02, не проверено).** Проверки:
   - `getprop ro.product.cpu.abilist`;
   - время до первого кадра;
   - seek в середину и назад;
   - PSS и lowmemorykiller за 60 минут 4K HEVC HDR;
   - сворачивание на 10 минут и возврат;
   - заполнение кеша приложения;
   - нагрев и CPU;
   - всё сравнить с внешним TorrServer.

**Критерии успеха (предложение, утверждает владелец).** Все значения — относительно внешнего TorrServer на той же раздаче (≥ 20 сидов, 4K) и в той же сети.

| Метрика | Порог |
| --- | --- |
| Время до первого кадра | не хуже базы более чем на 30 %, абсолютно ≤ 20 с |
| Seek в середину файла | воспроизведение возобновилось ≤ 10 с, без ошибки плеера |
| Память | PSS движка ≤ 300 МиБ при кеше ≤ 128 МиБ; нет убийства приложения LMK за 60 мин на ТВ 2,4 ГБ |
| Размер | прирост release APK ≤ 15 МБ на ABI |
| Остановка | после `close()` и выхода из плеера движок освобождает порт и кеш согласно политике ≤ 3 с; после force-stop нет живого процесса |
| Стабильность | 0 native crash за прогон набора contract tests × 10 |

Отчёт прототипа — `docs/checks/` с датой, командами, выводом, кодами выхода; ADR — после выбора владельца.

## Разведка nuvio-engine 2026-11-30

После [решения 2026-11-30](../11-decisions.md#2026-11-30-владелец-состав-r1) (движок в R1, основной кандидат nuvio-engine, в процессе приложения внутри сервиса, только 127.0.0.1) проверены тег [`v0.1.7`](https://github.com/NuvioMedia/nuvio-engine/tree/371c9fa4f57cd8f025f3fec69d609fb44fee41c6) = commit `371c9fa4f57cd8f025f3fec69d609fb44fee41c6` и его Android AAR. Код приложения не писался. AAR скачан в `/tmp/claude-1000/nuvio-artifact` и разобран статически (`sha256sum`, `unzip`, `llvm-readelf`, `strings`), не запускался и в репозиторий не попал. Сборка из исходников, эмулятор и ТВ не использовались. Всё сказанное о поведении движка — **по чтению кода, не проверено запуском**.

### Главное

- Готовая сборка есть: AAR в GitHub Releases, тот же файл лежит в NuvioTV и NuvioMobile. Лицензии внутри AAR, рецепт сборки в репозитории есть, воспроизводимость **не проверена**.
- Прирост release APK без сжатия `.so`, как мы упаковываем сейчас: **7,57 МБ armeabi-v7a, 11,09 МБ arm64-v8a** (расчёт по размерам файлов, не сборка). Прежняя оценка «+4–6 МБ на ABI» занижена.
- HTTP-сервер движка слушает только 127.0.0.1. Сокет BitTorrent слушает все интерфейсы; UPnP, NAT-PMP, LSD и DHT включены жёстко.
- Блокирующее несовпадение с приложением: **один поток на торрент**. Наш `TorrentSelection` вторым `prepare` готовит внешние субтитры, а бесшовная смена серии готовит второй файл той же сессии — движок при этом остановит поток видео.
- armeabi-v7a для Google TV, 4K HDR источниками **не подтверждён**.

### ABI телевизора Google TV, 4K HDR

| Источник | Что говорит | Вес |
| --- | --- | --- |
| [Реестр решений, Q3](../11-decisions.md#открытые-вопросы) | Прошивка и ABI Google TV, 4K HDR требуют аппаратной проверки | Наш документ |
| [Профиль стенда](../27-ui-performance.md#target-tv-2026-11-22-первый-замер-на-втором-тв) | Google TV, 4K HDR (`Google TV, 4K HDR`, MT5896) — armeabi-v7a, измерено 2026-11-22 | Другая модель |
| [rive-flutter #667](https://github.com/rive-app/rive-flutter/issues/667), [заявка профиля 65C9K](https://github.com/LSPosed/LSPrivilege/issues/938) | ТВ на MT5896, Android 14 — 32-битное окружение armeabi-v7a | Сообщения сообщества, другие модели |
| [terraglyph-engine PR #195](https://github.com/barefootbetters/terraglyph-engine/pull/195) | ТВ 65Q77K — только `armeabi-v7a,armeabi`, arm64 APK не ставится | Сообщение сообщества, другая модель |
| [cleanmytv, список устройств](https://github.com/wingedpanther/cleanmytv/blob/b44239fb39d4870a23fa2fdeb26d774cc4145162/docs/KNOWN-DEVICES.md) | C89B 85″ — локальный вариант Google TV, 4K HDR, Android 14; ABI не указан | Прямой информации об ABI нет |
| Поисковая выдача по [FlatpanelsHD](https://www.flatpanelshd.com/tcl_c855_qled_2024.php) | SoC Google TV, 4K HDR — MediaTek Pentonic 700 (MT9653 / MT5896) | Сама страница спецификаций не прочитана |

Прямого `ro.product.cpu.abilist` с Google TV, 4K HDR не найдено. Вывод: armeabi-v7a вероятен (оценка по соседним моделям), статус → A02, не проверено. На выбор артефакта это не влияет: release выпускается для обоих ARM ABI, а AAR содержит оба. Подтверждение — `adb shell getprop ro.product.cpu.abilist` на самом ТВ.

### Готовые сборки

| Где | Что найдено |
| --- | --- |
| [GitHub Releases](https://github.com/NuvioMedia/nuvio-engine/releases) | AAR во всех релизах v0.1.0…v0.1.7; в каждом четыре ABI: armeabi-v7a, arm64-v8a, x86, x86_64 (наличие всех четырёх проверено распаковкой только для 0.1.7) |
| [NuvioTV `app/libs`](https://github.com/NuvioMedia/NuvioTV/tree/0398a480f866893addd677471a4c5d8f979b03f9/app/libs), [NuvioMobile `composeApp/libs`](https://github.com/NuvioMedia/NuvioMobile/tree/322f59447e1df6e18a2c6992ac601a1da946ce40/composeApp/libs) | `lib-nuvio-engine-android-0.1.7.aar`, git blob `9780e0a41016b7e413860ea53efadb96a3c3f9ea` — побайтно совпадает со скачанным из релиза |
| Maven Central | Не найдено: поиск `nuvio` дал 0 результатов, `com/nuvio/` и `io/github/nuviomedia/` — 404 |
| JitPack `com.github.NuvioMedia:nuvio-engine` | Сборки 0.1.6 и 0.1.7 в статусе `Error` (в корне нет Gradle-проекта) |
| GitHub Packages | Не проверено: у токена нет права `read:packages` |
| Сторонние сборки и форки | Исчерпывающий поиск не проводился |

**Артефакты релизов** (SHA-256 — поле `digest` GitHub API; локально пересчитан только 0.1.7):

| Тег | Commit | Дата | Размер AAR, байт | SHA-256 |
| --- | --- | --- | --- | --- |
| [v0.1.7](https://github.com/NuvioMedia/nuvio-engine/releases/download/v0.1.7/nuvio-engine-android-0.1.7.aar) | `371c9fa4f57cd8f025f3fec69d609fb44fee41c6` | 2026-11-26 | 16 466 966 | `6c14145adde5755f16d179b33bacf75e3b1b1fae81afa1b611ca96beaba1cc47` |
| [v0.1.6](https://github.com/NuvioMedia/nuvio-engine/releases/download/v0.1.6/nuvio-engine-android-0.1.6.aar) | `167f8541d2e07212a9cf7034b9ca4a0c3b6be4d3` | 2026-10-23 | 16 371 515 | `66b049a3625bfdc39c3b5d25a0af9bbc127c530512617e9f57cd988c019d33d6` |
| [v0.1.5](https://github.com/NuvioMedia/nuvio-engine/releases/download/v0.1.5/nuvio-engine-android-0.1.5.aar) | `99a18601fa12858cc8c62576dc72b87edbd81b9a` | 2026-10-14 | 16 311 008 | `2b33feabfa7ae7cdd867463e8b2c91d5e3ea3c2a671f38d762c6315934acacd3` |

**Файлы внутри AAR 0.1.7:**

| Файл | SHA-256 | ELF Build ID |
| --- | --- | --- |
| `jni/armeabi-v7a/libnuvio_engine.so` | `0454bf2a96660a858698c782129725e577ea4a058c726002c74f34b6ec42315c` | `635d76b6bcd7a0f0d35ce3c857dafcf7f62bb484` |
| `jni/arm64-v8a/libnuvio_engine.so` | `74581f00c5e52e2330b66ffee6f3433813711f41985a51d87348da762906cb0a` | `df6227033595234908f0649ca9ff6980e637cd68` |
| `jni/x86/libnuvio_engine.so` | `bea35679394105e89e46022f5efdad4bce762a7606302712bf58cc649cc15a7f` | `4f58f48b828d2c68be5342080ba3ee9c941088db` |
| `jni/x86_64/libnuvio_engine.so` | `a95b74dbe2d643cf17f7a5434dfa239f3a20468d43c326d047d6a478b8a8ea49` | `fb7c875747fe035efed29e78fb2f5940d20dabcc` |
| `classes.jar` | `b36c274acdd211acc661523942bc803f0122f7d325408549f03424b2315ba474` | — |

Статическая проверка всех четырёх `.so`: выравнивание сегментов `LOAD` 16 КБ; зависимости только `libc`, `libm`, `libdl`; 38 экспортированных символов; строки `OpenSSL 3.5.7`, `libtorrent/2.0.12.0`, `Nuvio Engine/0.1.7`; clang 21.0.0 (`r563880c`, согласуется с NDK r29 — оценка). `AndroidManifest.xml` AAR: `minSdkVersion 24`, разрешение `INTERNET`. Символы для разбора native-падений не опубликованы.

**Лицензия и notices.** Проект — GPL-3.0-or-later. В `classes.jar!/META-INF/` лежат `NUVIO_ENGINE_LICENSE.txt`, `NUVIO_ENGINE_THIRD_PARTY_NOTICES.md` (совпадает с файлом в репозитории), `LIBTORRENT_LICENSE.txt` (BSD-3 и вложенные), `TRY_SIGNAL_LICENSE.txt` (BSD-3), `OPENSSL_LICENSE.txt` (Apache-2.0), `BOOST_LICENSE_1_0.txt` (BSL-1.0). Попадут ли они в наш release APK после сборки и R8 — не проверено. Распространение с этим AAR требует условий GPL-3.0 для приложения (текст лицензии проекта пока отложен) и соответствующих исходников: commit движка, libtorrent с патчами, архивы Boost и OpenSSL, скрипты. Готового пакета исходников зависимостей в релизе нет — архивировать самим.

**Рецепт сборки** есть в репозитории, но не описан в README. Закреплено: OpenSSL 3.5.7 и Boost 1.86.0 по SHA-256, libtorrent `740a0b9aeabe00e762cc0efe4a0f27593db2550b` с патчами из `cmake/patches`, NDK 29.0.14206865, CMake 4.1.2, Gradle 8.13 (с SHA-256 дистрибутива), AGP 8.13.2, Kotlin 2.3.0, Java 17 ([build.gradle.kts](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/platform/android/engine/build.gradle.kts), [build-android-openssl.sh](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/scripts/build-android-openssl.sh), [Dependencies.cmake](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/cmake/Dependencies.cmake)). Команды выведены из этих файлов и **не запускались**:

```sh
git clone https://github.com/NuvioMedia/nuvio-engine.git && cd nuvio-engine
git checkout 371c9fa4f57cd8f025f3fec69d609fb44fee41c6
cd platform/android && ./gradlew :engine:assembleRelease
../../scripts/verify-android-aar.sh engine/build/outputs/aar/engine-release.aar   # имя файла — по умолчанию AGP
```

Пробелы происхождения:

- В репозитории нет CI (0 workflows), attestation для AAR не найдена, тег `v0.1.7` не подписан.
- В `.so` вшиты пути вида `/Users/<разработчик>/Projects/nuvio-engine/platform/android/engine/.cxx/RelWithDebInfo/…`: релиз собран на личной машине с macOS. Побайтного совпадения своей сборки с релизом ожидать нельзя (оценка).
- Зависимости Gradle не закреплены проверкой хешей.
- Зависимости отстают: после libtorrent 2.0.12 вышли 2.0.13–2.0.16 с исправлениями (в том числе проверки границ в merkle-дереве, use-after-free в uTP, ужесточение HTTP-редиректов — [релизы](https://github.com/arvidn/libtorrent/releases)); после OpenSSL 3.5.7 вышли [3.5.8](https://github.com/openssl/openssl/releases/tag/openssl-3.5.8) (Moderate) и [3.5.9](https://github.com/openssl/openssl/releases/tag/openssl-3.5.9) (High). Применимость уязвимостей к движку не анализировалась.

### Размер

| Файл | В AAR без сжатия, байт | В AAR сжато, байт |
| --- | --- | --- |
| armeabi-v7a `.so` | 7 570 588 | 3 509 988 |
| arm64-v8a `.so` | 11 087 496 | 4 449 626 |
| x86 `.so` (только debug) | 10 864 936 | 4 209 481 |
| x86_64 `.so` (только debug) | 11 583 536 | 4 201 190 |
| `classes.jar` | 99 213 | 94 545 |

Наши release APK хранят `.so` без сжатия (проверено `unzip -v` по APK из основного checkout, файлы от 2026-11-26, ревизия их сборки не устанавливалась):

| APK | Сейчас, байт | С движком, байт (расчёт) | Прирост |
| --- | --- | --- | --- |
| armeabi-v7a | 19 919 329 | ≈ 27 489 917 | +7,57 МБ (+38 %) |
| arm64-v8a | 21 579 167 | ≈ 32 666 663 | +11,09 МБ (+51 %) |
| universal (две ARM) | 34 288 940 | ≈ 52 947 024 | +18,66 МБ (+54 %) |

Расчёт не включает выравнивание ZIP и dex (оценка: dex после R8 < 0,1 МБ). Со сжатыми библиотеками (`useLegacyPackaging = true`) APK вырос бы на 3,5 / 4,4 МБ, но при установке `.so` распаковывается отдельной копией, а настройка действует на все библиотеки приложения (так делает NuvioTV: `extractNativeLibs="true"`). Замер реальной сборкой — в прототипе.

### API

Три слоя: Kotlin `com.nuvio.engine.NuvioEngine` → внутренний JNI `NativeBridge` → C API [`nuvio_engine.h`](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/include/nuvio_engine/nuvio_engine.h) (`NUVIO_ENGINE_API_VERSION 3`). Обратных вызовов из native нет: Kotlin раз в 20 мс опрашивает очередь событий на `Dispatchers.IO`. Транзитивная зависимость — `kotlinx-coroutines-core` 1.8.1 (у нас 1.11.0).

| Kotlin API ([NuvioEngine.kt](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/platform/android/engine/src/main/kotlin/com/nuvio/engine/NuvioEngine.kt)) | Поведение |
| --- | --- |
| `create(config, dispatcher)` | Синхронный, с вводом-выводом (экспорт системных CA в PEM) — вызывать вне главного потока |
| `addMagnet(uri)` (≤ 16 КиБ), `addTorrent(bytes)` (≤ 4 МиБ) | `suspend` **до готовности метаданных**; возвращает ID — hex infohash (40 для v1, 64 только для v2). Без таймаута. Торрент добавляется в `upload_mode`, до `prepareStream` файлы не качаются |
| `files(id)` | `index` (с 0), `offset`, `size`, `path`, `pathTruncated` (путь ≥ 1024 байт обрезается) |
| `prepareStream(id, fileIndex?, filenameHint?, minimumContiguousBytes)` | → `NuvioStream(id, url, torrentId, fileIndex, fileSize)`; выбранный файл получает приоритет, остальные — `dont_download`; прежние потоки этого торрента останавливаются; предзагрузка ≤ 64 МиБ необязательна |
| `stats` (`StateFlow`, раз в 1 с), `currentStreamStats(streamId)` | Первый — **общий по всем торрентам**; второй — по потоку: `contiguousReadyBytes` (непрерывно от начала файла), `verifiedFileBytes`, `deliveredBytes`, блокирующие куски |
| `events` (`Flow`) | `TorrentAdded`, `TorrentMetadataReady`, `TorrentError`, `StreamPrepared`, `TorrentRemoved`, `StreamStopped`, `DiskCacheReclaimed`; буфер 128, при переполнении старые теряются |
| `stopStream`, `removeTorrent`, `reclaimDiskCache(target)` | `removeTorrent` стирает resume-данные, но не обязательно payload сразу; очистка кеша выполняется, только когда нет активных запросов |
| `shutdown()` / `close()` | `close` блокирует поток: сохранение resume и выгрузка торрентов с двумя сроками по 5 с, затем join потоков |

HTTP ([http_protocol.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/http/http_protocol.cpp), [libtorrent_stream_bridge.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/torrent/libtorrent_stream_bridge.cpp)): `GET`/`HEAD`, один диапазон `Range` → 206, несколько → 416, неизвестный или остановленный поток → 404, `Connection: close`, заголовки авторизации не нужны. `Content-Type` — по расширению (`mp4`, `mkv`, `webm`, `avi`, `ts`/`mpg`, `mov`, `mp3`, `flac`; остальное, включая `m2ts`, — `application/octet-stream`). Три тайм-аута, важных для плеера:

- Поток без HTTP-запросов удаляется через 30 с по умолчанию. NuvioTV ставит `streamInactivityTimeoutMilliseconds = 0` ([TorrentEngineConfig.kt](https://github.com/NuvioMedia/NuvioTV/blob/0398a480f866893addd677471a4c5d8f979b03f9/app/src/main/java/com/nuvio/tv/core/torrent/TorrentEngineConfig.kt)); нам тоже нужен 0.
- `send` на клиентском сокете имеет тайм-аут 5 с: если плеер перестал читать (пауза с полным буфером), соединение закроется. Media3 должен переоткрыть поток с `Range` — проверить паузу на 10+ минут.
- Ожидание куска — 60 с без прогресса, затем соединение обрывается.

#### Соответствие `TorrentEngine`

| Наш контракт ([TorrentEngine.kt](../../legacy/core/model/src/main/kotlin/app/plasmatv/core/model/torrent/TorrentEngine.kt)) | Через nuvio-engine | Чего не хватает / что делает адаптер |
| --- | --- | --- |
| `probe()` | `NuvioEngine.version` + `protocolBackendVersion` | Нет ошибки «библиотека не загрузилась» в `TorrentEngineError` (нет `.so` под ABI → `UnsatisfiedLinkError`) |
| `open(Magnet)` — вернуть сразу после приёма | `addMagnet` ждёт метаданные | Адаптер берёт infohash из локатора, запускает `addMagnet` в своём scope и сразу отдаёт сессию |
| `open(TorrentFile)` | `addTorrent(bytes)` | Сам скачивает `.torrent` через `TorrentFileFetcher` (редирект → magnet). v2-only ID не разбирается нашим `InfoHash` → `UnsupportedLocator` |
| `awaitMetadata(timeout)` | Завершение `addMagnet` + `files` | Свой таймаут → `MetadataTimeout`. Названия торрента нет (`name = null`). Отфильтровать pad-файлы BEP 47, не проверять обрезанные пути как точные |
| `prepare(fileId)` → `StreamHandle` | `prepareStream(id, fileId)` без подсказки имени; `uri = url`, `sizeBytes = fileSize`, заголовков нет, MIME — свой | Неверный индекс движок молча заменяет самым большим видео ([file_selection.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/torrent/file_selection.cpp)) → проверять до вызова и кидать `FileNotFound`. Параллельный `prepare` того же торрента даёт ошибку «already pending» — сериализовать |
| Несколько `StreamHandle` одной сессии | **Нет** | `TorrentSelection.readyFor` после видео вызывает `prepare` для субтитров; `stage` готовит следующую серию из той же раздачи. Варианты: патч движка (несколько маршрутов на торрент); либо скачивать субтитры целиком в локальный файл **до** `prepare` видео и отказаться от бесшовной смены внутри раздачи. Решение — до production |
| `stats()` | `stats` + `currentStreamStats` | `state` выводить самим; пиры, сиды и скорость — **общие по движку**, а не по торренту; `knownPeers` → `totalPeers`; `contiguousReadyBytes` → `preloadedBytes` (после вытеснения начала файла смысл отличается от TorrServer) |
| `close()` идемпотентный | `stopStream` + `removeTorrent` (+ `reclaimDiskCache`) | Повтор даёт «torrent not found» — глотать. Один торрент на infohash: нужен счётчик ссылок на сессии. `close` сразу после `open` может обогнать добавление |
| Отмена (все функции cancellable) | Отмена корутины только перестаёт ждать | Native-команда выполняется дальше; отменённый `prepare` оставляет живой поток. Адаптер при отмене сам вызывает `removeTorrent`/`stopStream`. Второй `addMagnet` того же хеша до метаданных оставляет первого ждать вечно |
| `TorrentEngineError` | `NuvioEngineException(status, message)`; статусы 1–10 только у синхронных вызовов, асинхронные — `-1` и текст | Свести: ошибка добавления → `Rejected`, «not found» → `SessionClosed`, прочее → `InvalidResponse(reason)`. Нет отдельных «нет места», «движок не инициализирован», «движок умер» |
| — | `events` с `requestId = 0`: ошибки во время просмотра (`ENOSPC`, диск) | В контракте нет канала асинхронных ошибок: плеер увидит только HTTP-ошибку |
| — | Создание, пересоздание при смене настроек, `shutdown` | В контракте нет жизненного цикла движка и управления кешем — это зона сервиса |

Чего нет в самом движке: статистики по торренту, лимита скорости загрузки, выбора порта BitTorrent, настроек DHT/LSD/UPnP/прокси/шифрования, добавления трекеров отдельно от magnet, кодов асинхронных ошибок, отмены команд.

### Память, кеш и соединения

Настройки [`NuvioEngineConfig`](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/platform/android/engine/src/main/kotlin/com/nuvio/engine/NuvioEngineConfig.kt) (применяются при создании движка):

| Параметр | По умолчанию | Смысл |
| --- | --- | --- |
| `storageMode` | `Disk` | `Memory` — payload только в RAM |
| `diskCacheCapacityBytes` | 2 ГиБ | Квота диска; 0 допустим |
| `memoryStorageCapacityBytes` | 256 МиБ | Бюджет режима `Memory`, > 0 |
| `memoryCacheCapacityBytes` | 64 МиБ | **Отдельный** кеш проверенных кусков для HTTP, в обоих режимах; 0 допустим |
| `torrentProfile` | `Balanced` | Соединения: `Soft` 35, `Balanced` 120, `Fast` 200 (лимит, скорость подключения и стартовый boost одним числом) |
| `uploadMode`, `uploadLimitBytesPerSecond` | `Unlimited`, 0 | `Disabled` / `Unlimited` / `Limited`. По умолчанию раздача без лимита — задавать явно |
| `listenPort` | 0 | Порт **HTTP loopback**, не BitTorrent |
| `streamInactivityTimeoutMilliseconds` | 30 000 | 0 — не удалять поток |
| `warmTorrentTimeoutMilliseconds` | 60 000 | Пауза торрента после остановки потока; 0 — не ставить |
| `dataDirectory`, `cacheDirectory`, `tlsCaBundle` | —, —, системные CA | Состояние, payload, доверенные корни |

Зашито в код (менять только патчем): readahead = четверть бюджета в пределах 64–256 МиБ; позади позиции сохраняется 64 МиБ (диск) или 16 МиБ (память) плюс края по 8 МиБ; резерв свободного места 512 МиБ; 8 HTTP-потоков и очередь 32 соединения; 64 запроса блоков на пира. Настройки libtorrent движок не меняет — действуют значения [2.0.12](https://github.com/arvidn/libtorrent/blob/740a0b9aeabe00e762cc0efe4a0f27593db2550b/src/settings_pack.cpp): `max_peer_recv_buffer_size` 2 МиБ на пира, `max_queued_disk_bytes` 1 МиБ, `send_buffer_watermark` 500 КиБ, `max_peerlist_size` 3000.

- **Бюджет мягкий.** Вытеснение проверяется раз в секунду и имеет нижнюю границу: диск — 144–336 МиБ на активный поток, память — 96–288 МиБ (расчёт по константам). Квота меньше границы не соблюдается.
- **Память в сумме** (оценка): бюджет хранилища + `memoryCacheCapacityBytes` + буферы пиров и libtorrent. Ограничивать надо все три: профиль `Soft`, малый кеш кусков.
- Конфиг NuvioTV для режима памяти — 1/8 RAM в пределах 128–512 МиБ, на low-RAM 128 МиБ; на ТВ 2,4 ГБ это около 300 МиБ ([PR #4832](https://github.com/NuvioMedia/NuvioTV/pull/4832)). Это выше предложенного нами порога PSS 300 МиБ вместе с кешем 64 МиБ; для прототипа начать с 128 МиБ или с режима `Disk`.
- На 32 битах риск mmap из варианта 3 здесь не действует: в режиме `Disk` явно выбран `posix_disk_io` (или свои piece-файлы на ФС без hole punching), в режиме `Memory` — своё хранилище.
- PSS, CPU и нагрев не измерялись.

### Loopback

**Да, HTTP-сервер слушает только 127.0.0.1** (IPv4): `AF_INET`, `address.sin_addr.s_addr = htonl(INADDR_LOOPBACK)`, настройки адреса нет ([loopback_server.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/http/loopback_server.cpp)). URL — `http://127.0.0.1:<port>/stream/<64 hex>`, токен из `/dev/urandom`. Проверка `ss -ltn` на эмуляторе не выполнялась.

- Другие приложения того же устройства могут соединиться с портом; защита — только токен в пути. `Access-Control-Allow-Origin: *`, `Host` не проверяется.
- `StreamHandle.toString()` печатает `uri` целиком — токен не должен попадать в логи.
- Cleartext до 127.0.0.1 уже разрешён нашим `network_security_config.xml`.
- **BitTorrent — другое:** `listen_interfaces = "0.0.0.0:0,[::]:0"`, включены DHT, LSD, **UPnP и NAT-PMP**, отключить их настройкой нельзя ([libtorrent_backend.cpp](https://github.com/NuvioMedia/nuvio-engine/blob/371c9fa4f57cd8f025f3fec69d609fb44fee41c6/src/torrent/libtorrent_backend.cpp)). Решение «другим устройствам LAN недоступен» выполняется для HTTP-доступа к потоку, но не означает отсутствия открытых портов. Снимаются ли правила UPnP на роутере после убийства процесса — не проверено (это одна из причин отказа от встроенного TorrServer в решении).

### Работа в процессе приложения

**Потоки движка** (по коду): рабочий поток runtime (цикл с ожиданием 25 мс), accept и 8 HTTP-воркеров, по монитору разрыва на каждый активный запрос, сетевые и служебные потоки libtorrent, плюс опрос событий из Kotlin каждые 20 мс. Живой, но простаивающий движок будит CPU десятки раз в секунду (оценка, не измерено) → уничтожать движок, когда он не нужен, и проверить по [производительности UI](../27-ui-performance.md).

| Риск | Основание | Мера |
| --- | --- | --- |
| Native-падение убивает UI и плеер | Функции C API в основном ловят исключения, в JNI-мосте своих `try/catch` нет; падения в потоках libtorrent не изолированы | Сервис с возможностью переноса в процесс (ниже); свои символы из своей сборки |
| LMK и нехватка адресного пространства на armeabi-v7a | Payload, кеш и буферы пиров в том же процессе, что плеер и Compose | Консервативные лимиты, замер PSS; отдельный процесс не уменьшает общий расход RAM |
| Фризы и ANR на слабом ТВ | [NuvioTV #4608](https://github.com/NuvioMedia/NuvioTV/issues/4608): 2 ГБ, armv7, Android 9 — фризы и три ANR после перехода на 1.1.0; закрыт ботом без разбора, причина не установлена | Воспроизвести профиль нагрузки в прототипе |
| Заполнение диска | [#4222](https://github.com/NuvioMedia/NuvioTV/issues/4222): активный поток рос без предела (0.1.5); исправление — вытеснение в 0.1.6 | Версия ≥ 0.1.6, тест на малом свободном месте |
| URL умирает вместе с потоком | [#3991](https://github.com/NuvioMedia/NuvioTV/pull/3991), [#4260](https://github.com/NuvioMedia/NuvioTV/pull/4260): пересборка плеера и внешний плеер получали 404 | Поток живёт, пока жива наша сессия, а не экран |
| Долгий `close` | До ~10 с блокировки | Только из scope приложения, не из главного потока |
| Незрелый API | README: «not yet considered production-ready» | Закреплённый артефакт; обновление — отдельной задачей с contract tests |

**Обёртка с переносом в `android:process` одной строкой** (предложение):

```xml
<service android:name=".TorrentEngineService" android:exported="false" />
<!-- перенос: добавить android:process=":torrent" -->
```

Одной строки достаточно, только если с первого дня выполнены условия:

1. Приложение общается с движком только через привязанный сервис и AIDL-интерфейс. В одном процессе `queryLocalInterface` отдаёт локальный объект, в разных — прокси; `TorrentEngine`/`TorrentSession` реализует клиентская обёртка.
2. Через AIDL идут только примитивы и `Parcelable`; команды — асинхронные с ID запроса и явным `cancel`. `.torrent` (до 4 МиБ) передаётся файлом или `ParcelFileDescriptor`, длинные списки файлов — порциями: лимит транзакции Binder около 1 МБ. В одном процессе это нарушение незаметно, поэтому тесты гонять и с `android:process`.
3. `linkToDeath` / `onServiceDisconnected` → `SessionClosed`, повторная привязка и открытие заново. Нужно и для единого процесса (перезапуск движка).
4. **`PlasmaApp.onCreate` должен пропускать инициализацию во втором процессе.** Сейчас он безусловно создаёт `AppContainer` и запускает жизненный цикл синхронизации — без проверки имени процесса появится вторая копия БД и синхронизации. Заложить проверку сразу.
5. Настройки движок получает параметром от клиента, а не читает DataStore сам.
6. Нативная библиотека загружается только в классах сервиса.

Нужен ли foreground-сервис `mediaPlayback` для внешнего плеера и поведение при `targetSdk 37` — проверить в прототипе. NuvioTV держит движок в процессе приложения (`@Singleton`), отдельного процесса не использует.

### Не проверено

- Запуск движка, сборка из исходников, повторяемость сборки, подключение AAR к нашему Gradle, прирост APK реальной сборкой.
- Range/seek с Media3, пауза, отмена, память, CPU, UPnP, `ss -ltn` — эмулятор `tv34` не использовался.
- ABI, декодирование и нагрузка на Google TV, 4K HDR → A02, не проверено.

## Источники

Ссылки на исходники указаны в тексте на закреплённые commit. Метаданные релизов получены 2026-11-30 через GitHub API (`gh api repos/<owner>/<repo>/releases`) и Maven Central (`curl -I`), без загрузки бинарников. Веб-источники:
- [Android 10 behavior changes](https://developer.android.com/about/versions/10/behavior-changes-10)
- [Qt Interest: Deploy custom binary with APK](https://lists.qt-project.org/pipermail/interest/2020-December/036104.html)
- [run native binary on android](https://u1f383.github.io/android/2025/06/15/run-native-binary-on-android.html)
- [golang/go#35744](https://golang.org/issue/35744)
- [golang-nuts: multiple SDK conflicts](https://groups.google.com/g/golang-nuts/c/vG8QB6tIqw4)
- [libtorrent features-ref](https://libtorrent.org/features-ref.html)
- [libtorrent wiki: memory mapped I/O](https://www.github.com/arvidn/libtorrent/wiki/memory-mapped-I-O)
- [stremio-server-go](https://pkg.go.dev/github.com/M0Rf30/stremio-server-go)
- [Android TV: память](https://developer.android.com/training/tv/playback/memory)

## Вопросы владельцу

Только вопросы, меняющие выбор. Ответы 2026-11-30 — [уточнение о встроенном движке](../11-decisions.md#2026-11-30-владелец-встроенный-движок) и [состав R1](../11-decisions.md#2026-11-30-владелец-состав-r1).

- **Q1.** Какой прирост APK допустим для встроенного движка? Вариант 1 даёт оценочно +10–30 МБ на ABI, вариант 5 — +4–6 МБ. Жёсткий предел меньше 10 МБ переводит основным вариант 5. **Ответ не дан:** числовой предел не задан, замер — в A16.
- **Q2.** Должен ли встроенный движок быть доступен другим устройствам в LAN, как TorrServer в TorrServe (веб-интерфейс, другие клиенты)? «Да» усиливает вариант 1 и требует отдельного решения о безопасности. «Нет» — движок только на 127.0.0.1, варианты равны. **Отвечено 2026-11-30:** локальный HTTP только `127.0.0.1`.
- **Q3.** Допустим ли закреплённый готовый артефакт с SHA-256 и рецептом, как AV1 AAR ([референс](../16-reference-torrstream.md#происхождение-исходников-и-av1-артефакта))? Или движок обязательно пересобирается из исходников нашей сборкой? Это определяет стоимость обоих вариантов: тулчейн Go и NDK или CMake, NDK, OpenSSL и Boost в CI. **Отвечено 2026-11-30:** собираем сами в CI с закреплёнными версиями, готовый AAR `0.1.7` не используем.

## Открытые вопросы

- Q1 — числовой предел прироста APK не задан, замер в A16 (см. [Вопросы владельцу](#вопросы-владельцу)).
- Q2, Q3 — отвечены 2026-11-30 ([уточнение решения](../11-decisions.md#2026-11-30-владелец-встроенный-движок)).
- Q6 — отвечено 2026-11-30: патч форка для нескольких одновременных потоков на один торрент (внешние субтитры и смена серии внутри раздачи) с тестами в форке; см. [соответствие `TorrentEngine`](#соответствие-torrentengine).
- Q7 — отвечено 2026-11-30: собираем сами в CI с обновлёнными libtorrent и OpenSSL; готовый AAR `0.1.7` не используем из-за устаревших `2.0.12` / `3.5.7`.
- Q8 — отвечено 2026-11-30: патч форка, UPnP/NAT-PMP управляемые — один постоянный порт, удаление проброса при остановке, выключатель в настройках, по умолчанию включено.
- Q4. Пункты «по чтению кода, не проверено» проверить в прототипе: слушает ли `torrserverkit` все интерфейсы; запускается ли `lib*.so` как программа при `targetSdk 37`.
- Q5. Причина ухода Nuvio с TorrServer, кроме общего движка с мобильной версией, в PR не названа. Если важно — спросить у Nuvio (issue или обсуждение), не угадывать.
