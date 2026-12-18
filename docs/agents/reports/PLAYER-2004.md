# PLAYER-2004 — HTTP-ошибка при воспроизведении раздачи

Причина 404 на встроенном движке подтверждена в [STREAM-EXPIRY](STREAM-EXPIRY.md#воспроизведение-на-tv34): маршрут автоматически удалялся после 30 секунд без HTTP-запросов.

Дата проверки — 2026-12-17. Код — `c0ea3647`, уточнение пробы фокуса — `457563cd`. Сборка с юнит-тестами, debug APK, test APK и lint прошла после перезапуска Orca.

## 1. Отмена перехода между раздачами

Телевизионная ошибка из [отчёта TV2](A02-TV2-UI.md) на локальных фикстурах **не воспроизвелась**. До правки [PlaybackSwitchProbe](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/PlaybackSwitchProbe.kt) с реальным Media3 и подставным торрент-движком отменял переход на другую раздачу в трёх состояниях: ожидание метаданных, подготовка потока и буферизация. В третьем состоянии HTTP-фикстура подтвердила запрос нового плеера и удержала тело ответа. После каждой отмены оставались та же активная сессия и тот же экземпляр плеера. Воспроизведение продолжалось после перемотки с 24 до 7 с и затем до 32 с. Проба вызывает `cancelSwitch()`, который вызывает и обработчик Back на экране. Фикстура моделирует переход между раздачами, без автоподбора и оригинальных файлов.

До правки [EmbeddedEngineProbe](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/EmbeddedEngineProbe.kt) на двух живых локальных раздачах через реальный встроенный движок дал измеримые ответы. При закрытии кандидата его маршрут вернул **404**, Range действующего потока вернул **206**, запрос с позиции за пределами файла вернул **416**. Media3 стартовал с 32 с, перематывался и продолжал воспроизведение. Это исключает безусловное снятие текущего маршрута при закрытии кандидата в проверенной конфигурации. Сценарий с фазами переключения и опыт с двумя нативными раздачами выполнены разными пробами.

В теге AAR `v0.1.9-plasma.1` (commit `25eb1196bd3a98aa2ffeab31056338eedee40814`) `src/torrent/libtorrent_stream_bridge.cpp:454` возвращает 404 при отсутствии маршрута. `src/http/http_protocol.cpp:240` возвращает 416 для недопустимого или неподдерживаемого составного Range. В перечислении `ResponseStatus` этого тега 410 отсутствует. Тесты различают эти ответы встроенного сервера, но ответ в исходном A02 неизвестен. Приложение классифицирует 404, 410 и 416 одним заголовком. На старте 416 уже имеет ограниченную политику восстановления в [PlaybackFailure](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackFailure.kt). Политику восстановления и закрытие кандидата в задаче не меняли. Оснований править AAR по имеющимся данным нет.

## 2. Продолжение после смены движка

Телевизионная ошибка из [отчёта TV1](A02-TV1-PLAYBACK.md) **не воспроизвелась**. В исходном наблюдении не записаны HTTP-статус и поставщик ответа. До правки удалось воспроизвести отдельный дефект владения сессией. [TorrentSessionHolderTest](../../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/TorrentSessionHolderTest.kt) удерживает сохранение позиции после выхода с внешнего движка и открывает тот же infohash на другом backend. В старом коде счётчик `embedded.adds` равен 0 вместо 1: holder подхватывает ещё удерживаемую сессию внешнего движка. Тест не имитирует ответ 2004. Прямой старт Media3 с 32 с на реальном встроенном движке прошёл в отдельной пробе. Полный переход с реального TorrServer с сохранённой отметкой 3:06 и исходным файлом не проверялся.

[TorrentSessionHolder](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/TorrentSessionHolder.kt) теперь сопоставляет сессии и обязательства очистки по движку и infohash. Для TorrServer экземпляры клиента одного HTTP-эндпоинта сохраняют совместное владение. Старый движок закрывается независимо от нового, а одинаковый infohash открывается на выбранном движке. Тест проверяет регистрацию на выбранном движке, закрытие старого и доступность новой сессии после этого закрытия. Связь дефекта владения с телевизионным 2004 остаётся гипотезой.

## 3. Сообщения и диагностика

Тип фактического источника поступает из `StreamHandle`. У встроенного движка в заголовках и сообщениях об HTTP- и сетевых ошибках RU/EN и в запасных строках больше нет TorrServer. Внешний поток сохраняет прежний текст и кнопки. [PlaybackLanguageTest](../../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/PlaybackLanguageTest.kt) проверяет русские, английские и запасные строки для 401/403/404/410/416/429/503 и сетевой ошибки. Разметка `ErrorLayer` не менялась.

[PlaybackController](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackController.kt) пишет числовой HTTP-статус, тип источника и признак отменённого перехода у этого контроллера. В добавленных полях нет URL, заголовков, хешей и токенов.

## 4. Прогоны и мутации

Все прогоны за 2026-12-17. Gradle запускался в переднем плане с `--no-daemon`.

| Команда | Код | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew --no-daemon :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:testDebugUnitTest --tests '*TorrentSessionHolderTest'` до правки | 1 | 94,17 с | 22 теста, одно падение. Движок не получил регистрацию при смене. |
| `./gradlew --no-daemon :app-tv:assembleDebugAndroidTest` до правки | 0 | 26,36 с | `BUILD SUCCESSFUL`. |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*TorrentSessionHolderTest' --tests '*PlaybackLanguageTest' :engine:embedded:testDebugUnitTest :engine:torrserver:test` | 0 | 25,27 с | `BUILD SUCCESSFUL`, после устранения ошибки компиляции nullable HTTP-статуса в форматируемой строке (первый прогон: 1, 26,80 с). |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*TorrentSessionHolderTest'`, поиск и регистрация по одному infohash | 1 | 14,96 с | Снова упал тест смены движка. В дополнительной частичной мутации только поиска упали пять тестов повторного использования и ожидания drop (1, 17,89 с). Обе мутации сняты. |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*PlaybackLanguageTest'`, формирование сообщения без учёта типа движка | 1 | 18,52 с | Упал `only external stream failures refer to TorrServer`. Мутация снята. |

| `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` на `c0ea3647` | 0 | 152,82 с | `BUILD SUCCESSFUL`, отчёт `lint-results-debug.html`. |
| Та же полная команда на `457563cd` | 0 | 35,77 с | `BUILD SUCCESSFUL`, test APK пересобран, `lintDebug` завершён. |

Проверка приватности через `python3 tools/check-privacy.py` вернула 0 за 1,21 с (`privacy: 0 hits`). Проверка ссылок через `python3 docs/agents/check-links.py docs/04-architecture.md docs/agents/reports/PLAYER-2004.md` вернула 0 за 0,02 с.

## 5. Эмулятор tv34

`adb devices` показал свободный AVD. Первый запуск завершился с кодом 1 из-за нехватки места на разделе домашнего каталога. Запущен чистый экземпляр с копией `config.ini` в отдельном `ANDROID_AVD_HOME` на рабочем разделе, `emulator -avd tv34 -read-only -no-snapshot-save -no-window -port 5600`. После перезапуска Orca домашний раздел освободился. Повторные прогоны использовали исходный `tv34` в режиме read-only. APK и test APK устанавливались через `adb -s emulator-5600 install -r` (0, 10,68 с и 0, 3,58 с). Продакшен AAR совпал с SHA-256 в [пине](../../../gradle/engine.properties). HTTP-фикстура — локальный 70-секундный MP4 тестовых полос и тона H.264/AAC с ключевыми кадрами раз в секунду. Torrent-фикстура — `python3 engine/embedded/test-fixture.py /tmp/player-2004-torrent`, метаданные переданы через `adb -s emulator-5600 push /tmp/player-2004-torrent/a16.torrent /data/local/tmp/a16.torrent`.

| Проба до исправления | Код | Время | Вывод |
| --- | --- | --- | --- |
| `adb -s emulator-5600 shell am instrument -w -e phase cancel-seek app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.PlaybackSwitchProbe` | adb 0 | 8,88 с | Три сообщения `Cancel during … seek back and forward resumed`. |
| `adb -s emulator-5600 shell am instrument -w -e magnet <фикстура> -e alternateMagnet <вторая фикстура> app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.EmbeddedEngineProbe` | adb 0, instrumentation −1 | Не замерено | `discarded=404 live=206 pastEOF=416`, `playback_seek=true`, `seek_back=true`, `version=0.1.9-plasma.1`. |

| Проба на исправленном приложении | Код | Время | Вывод |
| --- | --- | --- | --- |
| `adb -s emulator-5600 shell am instrument -w -r -e phase cancel-seek app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.PlaybackSwitchProbe` | adb 0, instrumentation −1 | 14,69 с | Три фазы отмены, прежний плеер продолжил после обоих seek. |
| `adb -s emulator-5600 shell am instrument -w -r -e magnet <фикстура> -e alternateMagnet <вторая фикстура> app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.EmbeddedEngineProbe` | adb 0, instrumentation −1 | 11,03 с | 404 у закрытого кандидата, 206 у живого потока, 416 за концом файла. Старт с позиции и seek в обе стороны прошли. |
| `adb -s emulator-5600 shell am instrument -w -r -e phase embedded-error app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.PlaybackSwitchProbe` до уточнения пробы фокуса | adb 0, instrumentation 0 | 21,46 с | Текст и выделенная кнопка на снимке видны. Проверка белых пикселей в границах текстового узла ошибочно сочла фокус отсутствующим. |
| Та же проба после уточнения проверки фокуса | adb 0, instrumentation −1 | 4,98 с | `HTTP 404 fixture: embedded copy and D-pad focus verified`. |

Для пробы `embedded-error` локальный HTTP-сервер намеренно дал 404. Получено `httpStatus=404 engine=embedded cancelledSwitch=false`. В этой пробе источник помечен встроенным, тогда как HTTP-ответ выдаёт фикстура. Ответ от AAR отдельно измеряет `EmbeddedEngineProbe`.

На [снимках фокуса](PLAYER-2004-focus.jpg) 2004 и русский текст помещаются, фокус виден на всех шагах D-pad. Длинное тестовое название «Долгое путешествие в поисках дороги домой» поместилось целиком с номером сезона и серии на полном снимке 1920×1080. Сравнение с [макетом](../../design/design/screens/player-error.html) при 2 px/dp выявило прежнее расхождение за пределами ±4 dp: «Подробности» находятся в строке действий, в макете эта кнопка на следующей строке. Макет показывает ошибку декодирования 4003 с другим текстом и стартовым фокусом. Контроль разметки при одном и том же состоянии по макету не закрыт. Изменение расположения кнопок выходит за рамки PLAYER-2004.

`adb -s emulator-5600 emu kill` завершился с кодом 0 за <0,01 с. Свои HTTP-сервер и сид остановлены.

## 6. Повтор на ТВ

- TV2 → A02, не проверено. Вернуться из перехода S1E7 → S2E1 к S1E7, проверить воспроизведение и перемотку в обе стороны. При ошибке сохранить строку `httpStatus=… engine=… cancelledSwitch=…`.
- TV1 → A02, не проверено. Сохранить позицию на TorrServer, сменить движок, открыть исходный файл на той же отметке и затем с нуля. При ошибке сверить фактический движок в журнале и статус. При 404 проверять существование маршрута, при 416 — запрошенную позицию относительно длины файла.
- Аппаратное декодирование, HDR/DV/AFR и читаемость с дивана → A02, не проверено.

## 7. Версии и файлы

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Media3 1.11.1, Android Emulator 37.2.13.0, образ Android TV API 34 x86, FFmpeg n9.1, Python libtorrent 2.1.3.0, AAR 0.1.9-plasma.1.

- [Контракты движка и потока](../../../core/model/src/main/kotlin/app/plasmatv/core/model/torrent/TorrentEngine.kt), [адаптер TorrServer](../../../engine/torrserver/src/main/kotlin/app/plasmatv/engine/torrserver/TorrServerEngine.kt), [встроенный движок и его фикстура](../../../engine/embedded/).
- [Плеер](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/), [русские строки](../../../app-tv/src/main/res/values/strings_player.xml), [английские строки](../../../app-tv/src/main/res/values-en/strings_player.xml), пробы и JVM-тесты указаны выше.
- [HTTP-фикстура](../../../scripts/playback/flaky-server.py), [описание владения и диагностики](../../04-architecture.md).
