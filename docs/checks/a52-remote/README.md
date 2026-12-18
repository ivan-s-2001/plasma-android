# A52: мост команд ТВ, 2026-11-30

> **Архив.** Исторический документ от 2026-11-30. Не нормативен: действующие правила — [спецификация телефона](../../15-phone-remote.md), [задача A15-3](../../agents/tasks/A15-3.md).

Реализован `RemoteBackendImpl` для групп A52, канал внешней навигации, реестр активного контроллера, операции с таймаутом 120 с и отменой предыдущего запуска. Настройки/секреты/синхронизация — область A53, транспорт — A51. Вёрстка не менялась. Q5 выключен в единственной точке `RemoteFeatures.profileSwitching`; Q7 выключен, расширение протокола ввода поиска не объявляется.

По ответу координатора разрешены два расширения границ: подключение существующего `:remote:server` в `app-tv/build.gradle.kts` и изменения `ProfileRepository.kt`. Запись библиотеки сериализуется со сменой профиля тем же mutex и Room-транзакцией; повторная проверка ревизии выполняется перед записью. Создание/изменение профиля и его языка атомарны. Соль/хэш ПИН и сетевые локаторы не входят в DTO.

Перед финальным коммитом выполнен `git merge main`: сначала fast-forward `e311691` → `6efc450`, включая A25 AFR, после паузы — `6efc450` → `8614b8b`, включая A54. Собственные изменения сохранены и возвращены через адресный stash только файлов задачи, без конфликтов. Чужие исходные `node_modules/`, `package.json`, `pnpm-lock.yaml` не изменялись и в коммит не входят. `./gradlew --stop` не запускался.

## Матрица команд

| Группа | Реализация | Проверка |
| --- | --- | --- |
| `catalog.search/browse/genres/details/season` | `Catalog`, профильная история, избранное; FOR_YOU через существующий `ForYouPaging`/репозиторий рекомендаций | Юнит: проекция ID/оценки/ошибок; живой каталог не проверен |
| `releases.search` | `SearchCoordinator`, операция с прогрессом/результатом, привязка к клиенту и профилю | Юнит: ownership, сериализация результата A50, таймаут/отмена; эмулятор: тестовый координатор, реальный backend |
| `releases.files` | Временная сессия движка, `EpisodePlan`, гарантированное закрытие при ответе/отмене | Эмулятор: S01E03 → fileId 17, два закрытия для обычного и отменённого запроса |
| `play.auto` | `Sources.watch`, тот же автоподбор и выбор следующей серии в `SourcesViewModel` | Юнит: построение маршрута; эмулятор: запрос потреблён `PlasmaShell`, показана ошибка подготовки без ключа TMDB |
| `play.release` | Маршрут с непрозрачным ID раздачи/источником/hash и ID файла движка, текущий `PlayerOrigin` | Юнит: маршрут, замена старого запуска, origin, сериализация старого/нового стека; живой запуск раздачи не проверен |
| `playback.command` | Главный поток, проверка sessionId, play/pause/seek/seekBy/audio/subtitles/next/stop; stop с подтверждением | Юнит: stale, confirmation, границы перемотки; эмулятор: настоящий Media3/local WAV — pause/seek/play/stop; дорожки/next не проверены |
| `library.continue/favorites/history` | Репозитории активного профиля, страницы по 20 | Эмулятор: ответы трёх групп; юнит: ошибки профиля/идентичность серии |
| `favorite.toggle` | `FavoritesRepository.toggle` под защитой ревизии | Код подключён; отдельный успешный сетевой сценарий добавления не проверен |
| `history.remove/markWatched` | История и общий механизм sync tombstone; удаление с подтверждением; episode удаляет только эпизод | Эмулятор: markWatched, запрет удаления без подтверждения; удаление эпизода отдельно не проверено |
| `profiles.list/create/update/delete` | Общий репозиторий, лимит/последний профиль, язык, ПИН | Эмулятор: CRUD; юнит: общий `ProfilePins`, 5 ошибок/30 с |
| `profiles.switch/clearPin` | За одним флагом Q5, default false → UNSUPPORTED | Эмулятор: запрет по умолчанию; специально включённый тестовый backend — неверный/верный ПИН, смена, подтверждённое снятие ПИН |
| Снимок/события | Профиль/библиотека/операции/плеер, позиции глобально ≤1 Гц вне Compose, статистика торрента вне Compose | Эмулятор: Media3 и 1 Гц; общий транспортный epoch/sequence — A51 |
| Ввод поиска с ТВ | Q7 выключен | Не объявлен и не проверен до решения владельца |

## Проверки

Все даты — 2026-11-30; время Gradle — из его вывода. Логи последовательных проверок сохранены в `/tmp/a52-*.log`; значения секретов в отчёт не включались.

| Команда | Результат | Время |
| --- | --- | --- |
| `./gradlew :app-tv:compileDebugKotlin` (первый) | exit 1, два smart-cast между модулями; исправлены локальным приведением/nullable вызовом | 37 с |
| `./gradlew :app-tv:compileDebugKotlin` (повтор) | exit 0, BUILD SUCCESSFUL | 38 с |
| `./gradlew :app-tv:testDebugUnitTest :app-tv:assembleDebug :app-tv:lintDebug` | exit 0, BUILD SUCCESSFUL | 2 мин 48 с |
| `./gradlew :app-tv:testDebugUnitTest :app-tv:assembleDebugAndroidTest` | exit 0, BUILD SUCCESSFUL | 34 с |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest test :app-tv:lintDebug` после main | exit 0, BUILD SUCCESSFUL | 1 мин 40 с, затем 52 с и 33 с после уточнений |
| Та же команда после возобновления, до второго merge main | exit 0, BUILD SUCCESSFUL | 1 мин 20 с |
| Та же команда на финальном коде после merge `8614b8b` (включая сборку assets A54) | exit 0, BUILD SUCCESSFUL; `app-tv` 422 юнит-теста без ошибок, из них 18 A52 | 2 мин 31 с |
| `python3 docs/agents/check-links.py docs/15-phone-remote.md` | exit 0, без вывода | <1 с |
| `git diff --check` | exit 0, без вывода | <1 с |

Один из перекрывающихся ранних повторов Gradle прерван сигналом SIGINT только собственному процессу wrapper, когда более новый прогон уже завершился; результат прерванного запуска не считается успешной проверкой. Во время паузы финальный процесс и эмулятор завершились без итогового результата; после «Continue» проверки и свой эмулятор запущены заново, незавершённый прогон успешным не считается. Чужие процессы/демоны не останавливались; при возобновлении `adb devices` показывал чужой `emulator-5590`, к нему не обращались.

Эмулятор: `adb devices` до запуска показывал только чужой `emulator-5586`, к нему не обращались. Свой запуск: `$ANDROID_HOME/emulator/emulator -avd tv34 -read-only -no-snapshot-save -no-window -port 5588`; `sys.boot_completed=1`. Установка обоих APK: `adb -s emulator-5588 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` и `adb -s emulator-5588 install -r app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk` → exit 0, `Success`.

Инструментальная команда: `adb -s emulator-5588 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.RemoteBridgeProbe` → exit 0, `RemoteBridgeProbe OK`. Проверены Room-гонка записи/смены профиля и запрет старой ревизии, CRUD и Q5 обеих ветвей, библиотека/подтверждения, поиск/файлы/отмена, Media3 и вход в подготовку на ТВ. Первый запуск не нашёл instrumentation (exit 1); регистрация добавлена последней в тестовый манифест. Следующий выявил пустой новый fixture DB; исправлен явным созданием профиля; последующие прогоны — OK.

Финальный повтор на APK после merge `8614b8b`: exit 0, `RemoteBridgeProbe OK`, 17,00 с (измерено `time.monotonic` вокруг `subprocess.run`; `/usr/bin/time` отсутствует, первая попытка с ним завершилась exit 127 и тест не запускала). Финальные логи: `/tmp/a52-merged-final.log`, `/tmp/a52-probe-final.log`, `/tmp/a52-probe-final.time`. После выгрузки финального скриншота свой эмулятор остановлен `adb -s emulator-5588 emu kill`; чужой `emulator-5590` не затрагивался.

[Скриншот tv34 1920×1080](preparation-tv34.png): `play.auto` привёл к существующему экрану ошибки каталога, кнопка «Повторить» имеет видимый фокус. Получен `UiAutomation.takeScreenshot` внутри probe и выгружен `adb -s emulator-5588 exec-out run-as app.plasmatv.tv.debug cat cache/remote-preparation.png`; дополнительный live screenshot — `adb -s emulator-5588 exec-out screencap -p`. Изменений геометрии нет; отдельный замер допуска ±4 dp относительно макета не выполнялся.

Инструменты: OpenJDK 21.0.13.1+2, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, compileSdk 37, minSdk 28, Media3 1.11.1, coroutines 1.11.0, serialization 1.13.0, Room 2.8.5; adb 1.0.41 / android-tools 37.0.0p1, Android emulator 37.2.13.0 (16740729). Новых внешних зависимостей A52 нет; Node 24.15.0/pnpm 12.5.1 и плагин 7.1.0 пришли из main с A54.

## Ограничения и оставшиеся проверки

Реальные TMDB/Jackett/JacRed/TorrServer, сеть с телефоном и A51, выбор дорожек/субтитров/следующей серии, полный `play.release → TorrServer → видео`, UI-производительность под сетевой нагрузкой и API 28 в этом прогоне не проверены. `connections` отражает локальное подключение/конфигурацию; `snapshot` не выполняет сетевой probe. Ревизия настроек в A52 равна 0, настройками владеет A53. Непрозрачные ID раздач живут в ограниченном процессном кеше; после перезапуска поиск нужно повторить. Снятие ПИН/смена профиля с телефона и ввод поиска на ТВ требуют решений Q5/Q7; флаг Q5 остаётся выключенным.

Физический телевизор, HDR/DV/AFR и декодирование Google TV, 4K HDR, читаемость с дивана → A02, не проверено. Эмулятор не является аппаратной приёмкой.

Изменённые файлы: `app-tv/build.gradle.kts`; `data/profile/ProfileRepository.kt`; `di/AppContainer.kt`; `remote/**`; `ui/navigation/{Routes,Navigator}.kt`; `ui/PlasmaShell.kt`; `ui/sources/SourcesScreen.kt`; `playback/PlaybackScreen.kt`; семь файлов юнит-тестов `remote/**`; `androidTest/AndroidManifest.xml` и `remote/RemoteBridgeProbe.kt`; `docs/15-phone-remote.md`; этот отчёт и скриншот.
