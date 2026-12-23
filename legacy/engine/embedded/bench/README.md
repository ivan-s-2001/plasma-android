# Стенд торрентного буфера

Используйте Linux, FFmpeg с libx264, Python 3 с libtorrent, adb и отдельный TorrServer MatriX.152. Для сетевых задержек нужны `unshare`, `ip`, `tc` и разрешённые пользовательские network namespaces. Результаты и фикстура хранятся вне git.

Запустите генератор из корня репозитория в отдельном терминале. Укажите IPv4 своего ПК, доступный с эмулятора. Файл занимает около 2,45 ГБ, длительность 220 с, видеопоток около 89 Мбит/с. Это синтетический 720p H.264 для проверки подачи данных на уровне битрейта ремукса.

```sh
python3 legacy/engine/embedded/bench/seed.py /tmp/plasma-bench --lan-ip "$BENCH_PC_IP"
```

Трекер отдаёт два TCP-сида. Оба metainfo содержат одинаковый private infohash и различаются адресом announce. `device.torrent` использует алиас хоста `10.0.2.2` для первого сида, `host.torrent` использует loopback ПК. Для запуска с другого устройства передайте доступный с него адрес первого сида через `--device-first-peer` и привяжите его через `--first-bind`. Второй сид должен иметь другой доступный IPv4 через `--lan-ip`. Раздавайте только этот файл и ограничьте доступ к портам 5688–5690 лабораторной сетью.

Для локального прогона проверьте `adb devices` и запустите свободный AVD в отдельном терминале. В примере ниже `BENCH_SERIAL=emulator-5578`.

```sh
"$ANDROID_HOME/emulator/emulator" -avd tv34 -no-window -no-audio -no-snapshot \
    -gpu swiftshader_indirect -port 5578
```

```sh
(cd legacy && ./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest)
adb -s "$BENCH_SERIAL" install -r legacy/app-tv/build/outputs/apk/debug/app-tv-debug.apk
adb -s "$BENCH_SERIAL" install -r legacy/app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk
for cache in 128 256 512; do
    bash legacy/engine/embedded/bench/run.sh "$BENCH_SERIAL" /tmp/plasma-bench \
        "/tmp/plasma-results/lan/$cache" "$cache"
done
```

Для TorrServer запустите отдельный экземпляр с пустым каталогом настроек и выполните следующее. Адрес `127.0.0.1:58090` с точки зрения Android доступен через `adb reverse`. Для LAN между разными устройствами вместо reverse привяжите HTTP-сервер к лабораторному адресу ПК и передайте этот адрес в `run.sh`.

```sh
TorrServer-linux-amd64 --ip 127.0.0.1 --port 58090 --path /tmp/plasma-bench-ts \
    --torrentaddr 127.0.0.1:5720
```

```sh
adb -s "$BENCH_SERIAL" reverse tcp:58090 tcp:58090
for cache in 256 512; do
    bash legacy/engine/embedded/bench/torrserver-cache.sh 58090 "$cache"
    bash legacy/engine/embedded/bench/run.sh "$BENCH_SERIAL" /tmp/plasma-bench \
        "/tmp/plasma-results/lan/torrserver-$cache" "$cache" http://127.0.0.1:58090/
done
adb -s "$BENCH_SERIAL" reverse --remove tcp:58090
```

Для серии с плохой сетью остановите генератор в его терминале и запустите его с флагом `--netem 60ms 1%`, сохранив каталог фикстуры. Повторите оба цикла с другим каталогом результатов. Для контроля накладных расходов посредника повторите 256 с `--netem 0ms 0%`. В этом режиме TCP от клиентов проксируется через Unix-сокеты в изолированный namespace, а `tc netem` применяется к внутреннему TCP обоих сидов в обе стороны. TCP-клиент и сид видят отдельные участки соединения. HTTP-трекер и поток Media3 в шейпинг не входят.

Проба использует реальные адаптеры, `PlayerLoadControl`, HTTP-источник и Media3 без видимой поверхности. Один запуск даёт ряд с интервалом около 1 с. `engine_version` — версия встроенного движка (`NuvioEngine.version`), с которой прошёл прогон. `start_ms` отсчитывается от создания/запуска плеера до первого READY, `open_ms` измеряет открытие/подготовку движка отдельно. `rebuffers` считает переходы в BUFFERING после первого READY, `stall_ms` суммирует их длительность в окне наблюдения. Общее число HTTP-байтов позволяет вычислить скорость между соседними точками. `peer_Bps` — статистика движка, `buffer_ms` — буфер Media3 впереди текущей позиции, `preloaded_bytes` — метрика самого движка, смысл которой различается между адаптерами. В середине окна `pss_kib` показывает PSS процесса пробы. `BENCH_SECONDS` задаёт продолжительность окна, по умолчанию 30 с.

Для перемотки после этого окна передайте `BENCH_SEEK_MS=170000`. Целевая позиция должна лежать во второй половине файла. Строка `seek` содержит позицию в миллисекундах, задержку до первого переданного байта из запроса во второй половине файла и задержку до возобновления воспроизведения. После освобождения плеера проба делает три запроса по 1 МиБ с HTTP 206: дальний Range, его повтор и Range с начала файла. Строка `range` содержит смещение, время до первого байта, полное время и число байтов.

В режиме netem вывод генератора содержит строки `seed,epoch_ms,seed_number,payload_bytes`. Разность счётчиков одного сида за интервал, выровненный по `play_epoch_ms`, даёт его скорость передачи BitTorrent payload. Счётчик включает повторно запрошенные блоки, если сид передал их ещё раз.

Для дополнительной длинной пробы с переключением запустите генератор с `--episode-pair`. Оба файла новой раздачи используют те же медиаданные. Например, при `BENCH_SECONDS=90 BENCH_SEEK_MS=170000` проба проигрывает первый файл, перематывает его, освобождает его поток и запускает второй файл в той же сессии. Вывод содержит `switch_ms` до начала воспроизведения второго файла и `session_closed=true` после закрытия. В этой пробе три отдельных запроса Range пропускаются.
