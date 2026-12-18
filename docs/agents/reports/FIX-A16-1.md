# FIX-A16-1 — правки по ревью встроенного движка

Дата проверок — 2026-12-07. Ветка `contributor/review-embedded-engine-a16`. Основание — [REV-A16-1](../reviews/REV-A16-1.md).

## Изменения

| Пункт | Коммит | Результат |
| --- | --- | --- |
| F1 | `2f38db2` | Таймаут метаданных возвращает `MetadataTimeout`. Чужая отмена проходит через `guarded`, собственные дедлайны операций дают `Timeout`. UI различает ошибки встроенного движка и TorrServer. Тест из ревью снова включён. |
| F3 | `73849c8` | После последнего `close` для infohash удаляется его payload, при старте очищаются остатки прошлого запуска. В конфигурации явно указаны 64 МиБ кеша памяти, 2 ГиБ дискового кеша и отдача без лимита скорости во время активной сессии. Квоты пока предварительные. [Политика кеша](../../06-torrents.md#сессия-и-поток). |
| F4 | `718677e` | JVM-тесты проверяют карту ошибок, таймауты, компенсацию отменённых `open` и `prepare`, владение сессиями и остановку движка. Сервис закрывает маршруты конкретной сессии, оставляя открытой общую регистрацию, пока у неё есть другие владельцы. |
| F2 | `eab9491` | Gradle получает AAR из GitHub Release форка по версии и SHA-256 из файла пинов. Кеш находится в `.gradle/embedded-engine/`, повторное чтение проверяет SHA-256. Для разработки сохранено `plasma.engineAar` в `local.properties`. Пин ждёт релиза `v0.1.0`. [Решение владельца](../../11-decisions.md#2026-12-07-владелец-поставка-aar-встроенного-движка). |
| Merge | `4201bd4` | Слит `main` на `9f0854b`. Единственный конфликт в строке A16 дорожной карты разрешён с сохранением критериев приёмки и ссылки на исходный отчёт. |

## Прогоны Gradle

Сборка использовала локальный AAR ENG-3 с закреплённым SHA-256. Время — прошедшее время команды.

| Команда | Код | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 | 53,35 с | `BUILD SUCCESSFUL`, 200 задач, 13 выполнено, 187 актуальны. XML — 826 тестов, 0 падений и ошибок, 4 пропуска. В `:engine:embedded` 16 тестов, все прошли. Lint — 0 ошибок, 39 предупреждений, 1 подсказка. |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest` | 0 | 161,73 с | `BUILD SUCCESSFUL`, 234 задачи. APK приложения и instrumentation собраны. |
| `./gradlew :engine:embedded:testDebugUnitTest --tests '*EmbeddedBackendTest.duplicateHashSharesPendingAddAndLastCloseDrops'` с M6 | 1 | 3,87 с | Тест падает при удалении `entries.remove(infoHash)` из `close`. |
| Та же команда с M7 | 1 | 1,38 с | Тест падает, если `checkOpen` игнорирует `closed`. |

Мутации применялись по одной и восстановлены до итогового прогона.

## Получение AAR

`gh release list --repo plasma-media/nuvio-engine` завершилась с кодом 0 за 0,61 с, список пуст. `gh release view v0.1.0 --repo plasma-media/nuvio-engine --json assets,tagName` вернула `release not found`. В [файле пинов](../../../gradle/engine.properties) оставлен `sha256=TODO`. Проверки ниже выполнены в отдельной копии, созданной из `git archive HEAD`, без `local.properties`.

| Команда | Код | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew --max-workers=2 test -x :app-tv:test -x :engine:embedded:test` | 0 | 20,56 с | `BUILD SUCCESSFUL`. Gradle выполнил тесты остальных модулей без задачи `:resolveEmbeddedEngineAar`. |
| `./gradlew --max-workers=2 :resolveEmbeddedEngineAar` с TODO | 1 | 0,90 с | `SHA-256 pin for nuvio-engine v0.1.0 is pending`. |
| `./gradlew --max-workers=2 :resolveEmbeddedEngineAar -Pplasma.engineAar=<изменённый ENG-3>` | 1 | 0,86 с | `nuvio-engine AAR SHA-256 mismatch`. |
| `./gradlew --max-workers=2 :resolveEmbeddedEngineAar --offline` с временным SHA ENG-3 и пустым кешем | 1 | 0,86 с | `nuvio-engine v0.1.0 is not cached`. |
| Та же команда с ENG-3 в кеше релиза | 0 | 0,48 с | `BUILD SUCCESSFUL`. Проверена автономная ветка чтения кеша. |
| Та же команда после дописывания байтов в кеш | 1 | 0,51 с | `nuvio-engine AAR SHA-256 mismatch`. |

## Эмулятор tv34

Запуск — `emulator -avd tv34 -read-only -no-snapshot-save -no-window -port 5600`. Сид — `python3 engine/embedded/test-fixture.py /tmp/fix-a16-fixture`. Оба APK установлены с `adb -s emulator-5600 install -r`, данные debug-приложения очищены на экземпляре с `-read-only`, затем `a16.torrent` передан в `/data/local/tmp/a16.torrent`. Установка приложения, instrumentation, очистка и передача файла завершились с кодом 0 за 3,26 с, 0,73 с, 0,05 с и 0,01 с соответственно.

| Команда | Код | Время | Вывод |
| --- | --- | --- | --- |
| `adb -s emulator-5600 shell am instrument -w -e magnet <magnet фикстуры> app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.EmbeddedEngineProbe` | adb 0, instrumentation −1 | 10,79 с | `range`, `playback_seek`, `a45_drop`, `torrent_file`, `shared_route_closed` и `cache_released` равны `true`. URL закрытой сессии получает HTTP 4xx, другой поток отдаёт 206 и проходит seek. |
| `adb -s emulator-5600 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.EmbeddedTimeoutProbe` | adb 0, instrumentation −1 | 8,36 с | `metadata_timeout_error=MetadataTimeout`, `metadata_timeout_ms=3006`, `close_after_cancelled_wait_ms=2024`. Текст ошибки не содержит TorrServer. |
| `adb -s emulator-5600 shell dumpsys activity services app.plasmatv.tv.debug` | 0 | 0,03 с | `(nothing)`. |
| `adb -s emulator-5600 shell run-as app.plasmatv.tv.debug ls -A cache/torrent-engine/payload` | 0 | 0,03 с | Пустой вывод. |
| `adb -s emulator-5600 emu kill` | 0 | <0,01 с | `OK: killing emulator`. После завершения `adb devices` пуст, сид остановлен, TCP 5688/5690 свободны. |

## Версии и оставшиеся проверки

- JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Coroutines 1.11.0, compile SDK 37. Android Emulator 37.2.13.0, образ TV API 34 x86, ffmpeg n9.1, Python libtorrent 2.1.2.0.
- Debug APK — 167 508 381 байт. В APK четыре `libnuvio_engine.so` (arm64-v8a, armeabi-v7a, x86, x86_64). Запущенный ENG-3 сообщил версию движка 0.1.7. [Происхождение и лицензии](../../../engine/embedded/README.md).
- Пин `v0.1.0` ждёт релиза. Первый сетевой download релизного AAR и воспроизводимость CI-сборки форка остаются открытыми.
- PSS, подбор квот, продолжительная нагрузка, отказ диска, UPnP/NAT-PMP на роутере, переключение на внешний TorrServer и визуальная сверка экрана настроек не проверялись. ARMv7 runtime, Google TV, 4K HDR, HDR/DV/AFR и читаемость с дивана → A02, не проверено.

## Изменённые файлы

- [Модуль движка](../../../engine/embedded/) — backend, кэш, клиент, AIDL-адаптер сервиса, кодирование ошибок, JVM-тесты и инструкция.
- [Контракт движка](../../../core/model/src/main/kotlin/app/plasmatv/core/model/torrent/TorrentEngine.kt), [сообщения UI](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/UserMessages.kt), [пробы tv34](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/).
- [Задача Gradle](../../../gradle/embedded-engine.gradle.kts), [файл пинов](../../../gradle/engine.properties), [корневая сборка](../../../build.gradle.kts), [сборка ТВ](../../../app-tv/build.gradle.kts) и [сборка движка](../../../engine/embedded/build.gradle.kts).
- [AGENTS.md](../../../AGENTS.md), [README](../../../README.md), [спецификация торрентов](../../06-torrents.md), [решения](../../11-decisions.md) и [дорожная карта](../../10-roadmap.md).
