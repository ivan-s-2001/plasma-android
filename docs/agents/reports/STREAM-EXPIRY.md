# STREAM-EXPIRY — срок жизни потока встроенного движка

Проверка от 2026-12-17. Код в коммите `cd76d1db`. Исходное наблюдение — 404 встроенного движка после отмены перехода на [TV2](A02-TV2-UI.md). Связанный разбор — [PLAYER-2004](PLAYER-2004.md).

## Воспроизведение на tv34

В Nuvio `25eb1196bd3a98aa2ffeab31056338eedee40814` значение по умолчанию в `src/core/engine.cpp:39` — 30 000 мс. `expire_inactive_streams` в `src/torrent/libtorrent_stream_bridge.cpp:815` удаляет просроченный маршрут и его якорь, после чего маршрутизация возвращает HTTP 404. Нулевое значение выключает автоудаление. `register_stream` создаёт новый случайный ID даже для прежнего файла (`libtorrent_stream_bridge.cpp:408`). Проба подтверждает, что два последовательных `prepare` того же файла возвращают разные URI.

[EmbeddedEngineProbe](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/EmbeddedEngineProbe.kt) читает видео до EOF и закрывает соединение, подготавливает ещё один маршрут того же видео и отдельный маршрут субтитров. Через 35 с запрашивает Range с начала всех трёх маршрутов. Media3 получает свежий маршрут, готовится с 38 с 45-секундного файла на паузе, дочитывает буфер до конца, ждёт ещё 35 с и перематывает на 0. Успех проверки Media3 требует, чтобы воспроизведение перешло за 1 с после перемотки.

| Сборка и прогон | Команда оболочки / instrumentation | Время | После EOF | Первый Range видео | Первый Range субтитров | Media3 |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| До правки, тестовый APK собран с полной пробой | 0 / 0 | 78,31 с | 404 | 404 | 404 | 2004 |
| После отключения автоудаления и добавления явного снятия | 0 / −1 | 78,98 с | 206 | 206 | 206 | Возобновилось, код 0 |
| Финальная сборка, включая проверку явного снятия | 0 / −1 | 75,95 с | 206 | 206 | 206 | Возобновилось, код 0 |

Время включает установку APK, если она выполнялась в прогоне. Перед изменением production-кода также выполнен ранний прогон без отдельной проверки первого Range видео. Получены 404 после EOF, 404 на первом запросе субтитров и 2004 при перемотке (81,33 с, оболочка 0, instrumentation 0). Отмена перехода для воспроизведения дефекта не требовалась.

В финальном прогоне `explicit_release=true` подтвердил 404 у трёх явно снятых маршрутов и 206 у оставшегося. Видео и сессия при этом оставались у пробы. Обычный режим того же `EmbeddedEngineProbe` с `-e magnet` и `-e alternateMagnet` из файла `alternate-magnet` прошёл за 8,47 с (adb 0, instrumentation −1). Вывод `discarded=404 live=206 pastEOF=416`, `playback_seek=true`, `seek_back=true`, `shared_route_closed=true`, `cache_released=true`.

Команды для прогона с локальным сидом. APK собираются Gradle, в первой команде используется Python с установленным `libtorrent`, сид работает в отдельном терминале.

```sh
/usr/bin/python3 engine/embedded/test-fixture.py /tmp/stream-expiry-fixture
adb -s emulator-5610 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk
adb -s emulator-5610 install -r app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk
adb -s emulator-5610 push /tmp/stream-expiry-fixture/a16.torrent /data/local/tmp/a16.torrent
adb -s emulator-5610 shell am instrument -w -r -e expiry true \
  -e magnet "'$(cat /tmp/stream-expiry-fixture/magnet)'" \
  app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.EmbeddedEngineProbe
```

## Владение и освобождение

| Сценарий | Поведение и проверка |
| --- | --- |
| Подготовленный поток, пауза, EOF | Таймаут Nuvio выставлен в 0 в [EmbeddedEngineConfig](../../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineConfig.kt). Реальные HTTP и Media3 проходят пробу выше. |
| Переход внутри одной раздачи | [PlaybackSession](../../../app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackSession.kt) принимает новый вывод и закрывает прежний контроллер перед commit. В `finally` освобождаются прежние видео и субтитры. Юнит-тест делает шесть переходов между двумя эпизодами и сверяет множество маршрутов после каждого. |
| Отмена или ошибка кандидата | После закрытия его контроллера `Standby.finish` снимает маршруты кандидата. `readyFor` снимает уже подготовленные маршруты при отмене или исключении. Тесты удерживают подготовку субтитров кандидата до отмены и проверяют прежний набор маршрутов. Сбой одного необязательного субтитра пропускает его, сохраняя видео и успешно подготовленные дорожки. |
| Повторная подготовка того же файла | `TorrentSelection` исключает URI, которые остаются у текущего плеера, из снятия при отмене и commit. Юнит-тест моделирует движок с совпадающими URI. |
| Возврат к файлам и новый выбор | `showFiles` освобождает набор Ready, сохраняя сессию. Новый выбор ждёт завершения предыдущей операции. Проба шести переходов проверяет пустой набор на списке и новые маршруты после выбора. Выход из встроенного плеера сначала закрывает контроллер, затем высвобождает маршруты и отдаёт сессию holder после сохранения позиции. |
| Замена субтитров | Новый Ready содержит дорожки своего файла, старый набор освобождается с прежним видео. Контроллер загружает исходные внешние субтитры при старте и переключает локальные дорожки, поэтому переключение языка внутри Ready не создаёт новый торрент-маршрут. |
| Статистика | [EmbeddedBackend](../../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedBackend.kt) выбирает первый видеомаршрут этой сессии, пропуская маршруты субтитров. Пока кандидат готовится, первым остаётся активное видео. После снятия старого первым становится новое. Это проверено юнит-тестами статистики и владения. |
| Закрытие раздачи | Закрытие остаётся страховкой для всех оставшихся маршрутов. Готовые маршруты освобождаются явно и при отдаче lease, поскольку holder может переиспользовать регистрацию. `releaseStream` переиспользует AIDL `stop`. Для TorrServer операция по умолчанию ничего не делает. |

Основные места реализации — [TorrentSelection](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/files/TorrentSelection.kt), [контракт TorrentSession](../../../core/model/src/main/kotlin/app/plasmatv/core/model/torrent/TorrentEngine.kt) и [EmbeddedEngineClient](../../../engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineClient.kt). Тесты — [TorrentSelectionTest](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/files/TorrentSelectionTest.kt), [ActiveSessionStatsTest](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/files/ActiveSessionStatsTest.kt), [EmbeddedBackendTest](../../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedBackendTest.kt), [EmbeddedEngineConfigTest](../../../engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineConfigTest.kt).

## Проверки и мутации

| Команда | Код | Время | Вывод |
| --- | ---: | ---: | --- |
| `./gradlew --no-daemon :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` до правки | 0 | 85,20 с | `BUILD SUCCESSFUL` |
| `./gradlew --no-daemon :app-tv:assembleDebugAndroidTest` до правки, полная проба | 0 | 30 с по Gradle | `BUILD SUCCESSFUL` |
| `./gradlew --no-daemon :engine:embedded:testDebugUnitTest :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` | 0 | 44 с по Gradle | `BUILD SUCCESSFUL` |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*TorrentSelectionTest' --tests '*ActiveSessionStatsTest'` | 0 | 35 с по Gradle | 36 тестов, 0 ошибок |
| `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0 | 130,32 с | `BUILD SUCCESSFUL`, 2013 тестов (5 пропущены), ошибок 0. Lint сформировал HTML и SARIF, 57 предупреждений и 1 подсказка. |
| `python3 tools/check-privacy.py` | 0 | 6,51 с | `privacy: 0 hits` |
| `python3 docs/agents/check-links.py docs/04-architecture.md docs/agents/reports/PLAYER-2004.md docs/agents/reports/STREAM-EXPIRY.md` | 0 | 0,02 с | Ошибок ссылок нет |

Мутации выполнялись по одной и были сняты перед полной сборкой.

| Мутация | Команда | Код | Время | Падение |
| --- | --- | ---: | ---: | --- |
| Вернуть 30 000 мс | `./gradlew --no-daemon :engine:embedded:testDebugUnitTest --tests '*EmbeddedEngineConfigTest.ownedStreamsDoNotExpireInNativeEngine'` | 1 | 12,4 с | `ownedStreamsDoNotExpireInNativeEngine FAILED` |
| Оставить старые маршруты после commit | `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*TorrentSelectionTest.repeated episode commits keep just the current video and subtitles'` | 1 | 21,7 с | Проверка множества маршрутов после перехода |
| При отмене снять текущий набор вместо кандидата | `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*TorrentSelectionTest.discard removes only candidate routes and preserves reused URIs'` | 1 | 19,9 с | Проверка множества маршрутов после отмены |

Среда — JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Android SDK 37, эмулятор 37.2.13.0 / tv34 API 34, Media3 1.11.1, закреплённый AAR Nuvio 0.1.9-plasma.1.

## Проверка на физических ТВ

- TV2 → A02, не проверено. В сценарии S1E7 → S2E1 отменить переход, подождать свыше 35 с и перемотать назад за пределы буфера. Повторить успешный переход в той же раздаче и проверить смену внешних субтитров.
- TV1 → A02, не проверено. После смены движка подождать свыше 35 с в диалоге «Продолжить / Смотреть сначала» и выбрать продолжение. Первый запрос после простоя проверен на эмуляторе. Связь с историческим случаем TV1 остаётся гипотезой, поскольку для него не записали HTTP-статус и движок ответа.
- Если движок не выполнил снятие, маршрут может остаться зарегистрированным до закрытия сессии. Ошибка регистрируется без URL, штатный путь проверяет HTTP 404 у снятого маршрута.
