# Встроенный движок

`:engine:embedded` реализует `TorrentEngine` через закрытый AIDL-сервис.
JNI и native-сессии принадлежат сервису; добавление `android:process=":torrent"`
к его декларации переносит движок в отдельный процесс. Метаданные передаются
страницами по 32 файла, metainfo — файловым дескриптором (лимит 4 МиБ).
HTTP-поток слушает только `127.0.0.1`; BitTorrent слушает отдельный сохранённый
порт. Настройки `torrent.engine`, `torrent.listenPort`, `torrent.portMapping`,
`torrent.memoryCacheMiB`, `torrent.profile`, `torrent.upload` имеют scope DEVICE,
не синхронизируются. Конфиг читается только при создании движка: изменения
применяются после закрытия последней активной сессии и следующего открытия.

## Закреплённый артефакт

Gradle загружает `nuvio-engine-android-0.1.9-plasma.2.aar` из GitHub Release v0.1.9-plasma.2
форка `plasma-media/nuvio-engine`. Версия и SHA-256 хранятся в
[gradle/engine.properties](../../gradle/engine.properties). Задача
`:resolveEmbeddedEngineAar` проверяет SHA-256 при каждой сборке. После
первой загрузки кеш `.gradle/embedded-engine/` доступен с `--offline`.

Для разработки можно переопределить AAR. Укажите абсолютный путь и SHA-256
этого файла в игнорируемом `local.properties`.

```properties
plasma.engineAar=/absolute/path/to/nuvio-engine-android.aar
plasma.engineAarSha256=<64 шестнадцатеричных символа в нижнем регистре>
```

Одноимённые Gradle properties имеют приоритет. Чтобы вернуться к релизному
артефакту, уберите оба локальных свойства.

База форка — NuvioMedia/nuvio-engine v0.1.7
(`371c9fa4f57cd8f025f3fec69d609fb44fee41c6`). Схема тегов форка — `vX.Y.Z-plasma.N`
(решение 2026-12-07); API движка возвращает версию из тега, `0.1.9-plasma.2`.
Тег `v0.1.9-plasma.2` указывает на коммит `5964a412cc76e47b9f65e7184771531318128889`.
[Релиз v0.1.9-plasma.2](https://github.com/plasma-media/nuvio-engine/releases/tag/v0.1.9-plasma.2),
[отчёт ENG-TAGS](https://github.com/plasma-media/nuvio-engine/blob/main/docs/reports/ENG-TAGS.md),
[отчёт FIX-ENG](https://github.com/plasma-media/nuvio-engine/blob/cd6f22a7d1a198f8965093cf915c71e7774e08f8/docs/reports/FIX-ENG.md).

SHA-256 AAR — `3f34ec31fb6daf5ee20dac5106d21674ca6a23f0ce104425e83762a5f725901a`
(совпал с `.sha256` релиза). Прежний релиз `v0.1.8` удалён: тег мог совпасть с upstream.
[build-results.json](https://github.com/plasma-media/nuvio-engine/releases/download/v0.1.8/build-results.json).

NDK 29.0.14206865, CMake 4.1.2, libtorrent 2.0.16, OpenSSL 3.5.10,
Boost 1.86.0; ABI armeabi-v7a, arm64-v8a, x86, x86_64, ELF 16 КиБ.
Лицензия движка (GPL-3.0-or-later), `NUVIO_ENGINE_THIRD_PARTY_NOTICES.md`
и лицензии libtorrent, OpenSSL, Boost и try_signal вложены в
`classes.jar/META-INF` внутри AAR и опубликованы отдельно в релизе.
При распространении необходимы соответствующие исходники и выполнение GPL,
включая исходники приложения. Полный пакет исходников проверяется в A16.
[Лицензия движка](https://github.com/plasma-media/nuvio-engine/releases/download/v0.1.8/NUVIO_ENGINE_LICENSE.txt),
[уведомления о сторонних компонентах](https://github.com/plasma-media/nuvio-engine/releases/download/v0.1.8/NUVIO_ENGINE_THIRD_PARTY_NOTICES.md).

## Кеш

Поток хранится только в RAM (`EmbeddedEngineConfig.kt`). Сервис по-прежнему
очищает payload после закрытия последней сессии infohash и перед запуском
движка: там могут остаться файлы прежнего дискового режима. Объёмы и режим
отдачи описаны в [спецификации](../../../docs/06-torrents.md#сессия-и-поток).
Созданный конфиг пишется в logcat с тегом `PlasmaEngine`.

## Проверки

Команды Gradle запускать из `legacy/`.
JVM: `./gradlew :engine:embedded:testDebugUnitTest` — fake native boundary,
ранний open, timeout метаданных, ID файлов, два потока, повторное открытие
одного hash, закрытие до метаданных, повтор drop после ошибки и защиту
новой регистрации от устаревшего close.

Эмулятор tv34 с установленными ffmpeg и python-libtorrent запустите
`python3 legacy/engine/embedded/test-fixture.py /tmp/a16-fixture`.
Скрипт генерирует собственное тестовое видео/субтитры, metainfo и magnet,
поднимает сид на 5688 и локальный tracker на 5690. Установите debug APK
и androidTest APK, скопируйте `/tmp/a16-fixture/a16.torrent` в
`/data/local/tmp/a16.torrent` эмулятора. Передайте содержимое файла `magnet`
параметром `-e magnet` для instrumentation
`app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.EmbeddedEngineProbe`.
Проверка использует реальный AIDL, native engine, Range 206, Media3 playback,
seek, A45 release, очистку payload, доступ к потоку второй сессии после
закрытия первой и повторное открытие через metainfo.

Статистика раздачи (`connectedSeeders`, `activePeers`, `totalPeers`,
`downloadSpeedBytesPerSecond`) берётся из `NuvioEngine.torrentStats(infoHash)`
(в том числе во время получения метаданных; при «not found» значения `null`).
`preloadedBytes` берётся из первого потока. Ошибки native не переносят произвольные сообщения/URL в UI.
Foreground notification активна от open до последнего успешного close.
