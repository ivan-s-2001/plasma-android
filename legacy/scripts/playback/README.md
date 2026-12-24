# Синтетические playback-проверки

Только `testsrc2` и синус 440 Гц, 40 секунд, 640×360/24 fps. Никаких результатов реального поиска. Зависимости тестового хоста: ffmpeg с libx264/libx265/dca, Python и system python-libtorrent (в проверке 2.1.2, BSD-3-Clause). Они не входят в Android-приложение.

```sh
legacy/scripts/playback/generate-fixtures.sh /tmp/plasma-fixtures
python3 legacy/scripts/playback/serve-fixtures.py /tmp/plasma-fixtures --advertise-ip <LAN_IPV4>
```

Fixture создаёт `.torrent`/список hashes и отдаёт JacRed JSON с magnet, HTTP tracker и BitTorrent seed (28763/28764). Передавать адрес, доступный TorrServer; `127.0.0.1` удалённому TorrServer не подходит. Файлы `.formats.json` фиксируют фактические профили ffprobe, имена не служат доказательством формата. Байты кодирования могут различаться между версиями ffmpeg/x264/x265.

Текущий адаптер приложения открывает только magnet. Для воспроизводимого получения метаданных без DHT сначала добавить **созданные** `.torrent` в тестовый TorrServer (`POST /torrents`, `action=add`, `link=http://<LAN_IPV4>:28763/<fixture>.torrent`, `save_to_db=false`). Это подготовка теста, а не реализация TorrentFile в приложении. Затем пройти главная → карточка → поиск → раздача → файл → Ready. При временной замене адреса поиска сначала сохранить актуальные настройки; после проверки восстановить байт-в-байт, удалить только hashes из `test-hashes.json` и сравнить исходные записи сервера. Настройки самого сервера не менять. Адреса/credentials пользователя в скрипт не подставлять и в репозиторий не сохранять.

Native probe (без открытия потока) проверяет библиотеку на реальном ABI устройства, supportsFormat, отсутствие HEVC в FFmpeg, безопасные сообщения и ограничение аудио fallback:

```sh
(cd legacy && JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest)
adb -s <device> install -r legacy/app-tv/build/outputs/apk/debug/app-tv-debug.apk
adb -s <device> install -r legacy/app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk
adb -s <device> shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.CodecProbe
```

Программное видео (nextlib) проверяется отдельной пробой: файлы по HTTP с хоста (`10.0.2.2` для AVD), production-рендереры, SurfaceView поверх MainActivity. Только синтетические fixtures, не пользовательские потоки:

```sh
python3 -I -m http.server 8000 --directory /tmp/plasma-fixtures
adb shell am instrument -w -e seconds 15 -e urls http://10.0.2.2:8000/hevc-yuv420p10le-aac.mkv app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.SoftwareVideoProbe
```

Отчёт: выбранные декодеры, rendered/dropped, CPU процесса, seek.

Устойчивость: `python3 -I legacy/scripts/playback/flaky-server.py <fixtures> --port 8001` (Range, лимит скорости, обрыв по `/__break?on=1`), затем `adb shell am instrument -w -e phase robust -e base http://10.0.2.2:8001 $P`. Дорожки: фикстура с двумя аудио и SRT (см. docs/17-ui-checks.md), `-e phase tracks -e url … -e srt …`. Экраны пультом: `UiProbe` (`-e screen player|files -e seconds 60`), затем `adb shell input keyevent …` и `adb exec-out screencap -p`.

История и resume (`HistoryProbe`, отдельная `history-probe.db`; нужен fixture ≥ 2 мин, например 3-минутный H.264 360p):

```sh
P=app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe
adb shell am instrument -w -e phase journal $P
adb shell am instrument -w -e phase play -e url http://10.0.2.2:8000/h264-360-3min.mkv $P
adb shell am force-stop app.plasmatv.tv.debug
adb shell am instrument -w -e phase resume -e url http://10.0.2.2:8000/h264-360-3min.mkv $P
``` Это не проверяет слышимость и не проходит playback вместо пользователя. Результаты фактического UI-прогона — docs/17-ui-checks.md. Для автоматической проверки аудио изолировать только sink-input эмулятора во временный PulseAudio/PipeWire null sink, измерить monitor на play/пауза, затем вернуть исходный sink и удалить временный. Общий monitor хоста содержит посторонние звуки и непригоден как доказательство.

Безопасный тег `PlasmaPlayback` содержит имена декодеров, typed поля ошибок и счётчики audio/video output при release; стандартный Media3 logger выключен. Не собирать необработанный logcat для отчёта: другие компоненты могут раскрывать source URL.

Для AVI с XviD GMC/QPel и двумя MP3-дорожками, разбитыми между чанками, используйте `python3 -I legacy/scripts/playback/generate-avi.py /tmp/plasma-fixtures/xvid-split-mp3.avi` (FFmpeg с libxvid и libmp3lame). `SoftwareVideoProbe` принимает `-e switchAudio true` и `-e seekMs 13000`, записывает частоту выбранной дорожки и счётчики вывода. `-e forceSoftwareAv1 true` доступен для изолированной проверки dav1d.

С `-e verifyAudioDelay true` та же проба сравнивает время запланированного вывода кадров для задержек 0, +250 и −250 мс при непрерывном воспроизведении. Нужен синтетический файл с аудио и видео длиной от 15 с. На файле с двумя аудиодорожками можно одновременно проверить смену дорожки и перемотку. Измерение заканчивается в рендерере и не включает обработку кадра телевизором.

Для MKV с цепочкой SeekHead используйте `python3 -I legacy/scripts/playback/generate-mkv-cues.py /tmp/plasma-fixtures/chained-cues.mkv`. После запуска `flaky-server.py` запрос `GET /__fail-range?once=1` вернёт 503 ровно на первый Range с ненулевым началом. Затем проверить готовность, продвижение позиции и seek через `SoftwareVideoProbe`.


## Переключение внутри плеера

`PlaybackSwitchProbe` проверяет реальные плееры Media3 и D-pad на синтетическом ролике. Тестовый движок считает открытые сессии и даёт воспроизводимо задержать метаданные или вернуть недоступный поток. В тесте используется отдельная БД.

```sh
mkdir -p /tmp/plasma-switch-fixture
ffmpeg -f lavfi -i testsrc2=size=320x180:rate=15 -t 120 -c:v libx264 \
  -preset ultrafast -crf 32 -movflags +faststart /tmp/plasma-switch-fixture/playback.mp4
python3 -I legacy/scripts/playback/flaky-server.py /tmp/plasma-switch-fixture --bind 127.0.0.1 --port 8016
```

После установки debug APK и APK тестов запустить на эмуляторе Android TV:

```sh
adb -s <emulator> shell am instrument -w \
  app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.PlaybackSwitchProbe
```

Аргумент `-e url <адрес>` переопределяет `http://10.0.2.2:8016/playback.mp4`.
