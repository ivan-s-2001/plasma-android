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

Gradle загружает `nuvio-engine-android-0.1.10-plasma.1.aar` из GitHub Release v0.1.10-plasma.1
форка `ivan-s-2001/nuvio-engine`. Версия и SHA-256 хранятся в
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

Ветка Cinema в `ivan-s-2001/nuvio-engine` основана на `plasma-media/nuvio-engine` v0.1.9-plasma.2
(`5964a412cc76e47b9f65e7184771531318128889`), чей upstream — NuvioMedia/nuvio-engine v0.1.7.
Тег `v0.1.10-plasma.1` указывает на `c0c924b6236ce0349f101990f4daf4a03eb43e6b`.
[Релиз v0.1.10-plasma.1](https://github.com/ivan-s-2001/nuvio-engine/releases/tag/v0.1.10-plasma.1), [результаты воспроизводимой сборки](https://github.com/ivan-s-2001/nuvio-engine/releases/download/v0.1.10-plasma.1/build-results.json).
SHA-256 AAR — `70b4bf0856b4a8360ced335f4c2af09e926746b4f960dd67fcea730987b3fa4b`.

NDK 29.0.14206865, CMake 4.1.2, libtorrent 2.0.16, OpenSSL 3.5.10,
Boost 1.86.0; ABI armeabi-v7a, arm64-v8a, x86, x86_64, ELF 16 КиБ.
Лицензия движка (GPL-3.0-or-later), `NUVIO_ENGINE_THIRD_PARTY_NOTICES.md`
и лицензии libtorrent, OpenSSL, Boost и try_signal вложены в
`classes.jar/META-INF` внутри AAR и опубликованы отдельно в релизе.
При распространении необходимы соответствующие исходники и выполнение GPL,
включая исходники приложения. Полный пакет исходников проверяется в A16.
[Лицензия движка](https://github.com/ivan-s-2001/nuvio-engine/releases/download/v0.1.10-plasma.1/NUVIO_ENGINE_LICENSE.txt),
[уведомления о сторонних компонентах](https://github.com/ivan-s-2001/nuvio-engine/releases/download/v0.1.10-plasma.1/NUVIO_ENGINE_THIRD_PARTY_NOTICES.md).

## Кеш

По умолчанию используется RAM. При явном включении USB поток может использовать
дисковый кеш в отдельной папке приложения. Сервис очищает временные данные
после последней сессии infohash и при запуске. Объёмы и режим
отдачи описаны в [спецификации](../../docs/06-torrents.md#сессия-и-поток).
Созданный конфиг пишется в logcat с тегом `PlasmaEngine`.

## Проверки

JVM: `./gradlew :engine:embedded:testDebugUnitTest` — fake native boundary,
ранний open, timeout метаданных, ID файлов, два потока, повторное открытие
одного hash, закрытие до метаданных, повтор drop после ошибки и защиту
новой регистрации от устаревшего close.

Эмулятор tv34 с установленными ffmpeg и python-libtorrent запустите
`python3 engine/embedded/test-fixture.py /tmp/a16-fixture`.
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
