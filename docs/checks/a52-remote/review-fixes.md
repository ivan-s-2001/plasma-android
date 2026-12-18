# A52: исправления W6, 2026-11-30

> **Архив.** Историческая проверка от 2026-11-30. Требования — [спецификация телефона](../../15-phone-remote.md), замечания — [W6-a52](../../agents/reviews/W6-a52.md).

Исправления поверх `913995d`; перед работой и итоговой проверкой влит main (последний merge `b4eb98a`, main `e9a2905`, включая A27 IntroSkip и документы решений владельца). Конфликт манифеста разрешён сохранением обеих регистраций probe, конфликт спецификации — сохранением утверждённых формулировок main и описания поведения моста. Собственный дифф A52 не добавляет внешних зависимостей, вёрстки или миграций. Исходные посторонние `node_modules/`, `package.json`, `pnpm-lock.yaml` не затронуты; `./gradlew --stop` не запускался.

Решение владельца, переданное координатором 2026-11-30: `RemoteFeatures.profileSwitching = true` по умолчанию, флаг сохранён; переключение и снятие ПИН используют существующие права и подтверждение. Отдельный быстрый ввод поиска с телефона не нужен: новых команд/событий нет, используется полное веб-приложение. Исходный [отчёт A52](README.md) отражает прежний флаг и остаётся историческим.

## Исправления

| Замечание | Изменение | Проверка |
| --- | --- | --- |
| R1 | Таймаут 120 с ограничивает только ожидание ответа телефону, не снимает маршрут и не освобождает ресурсы ТВ; независимый канал закрытия маршрута удалён. Выключенный автовыбор открывает обычный список. Ручной выбор/внешний плеер завершают операцию стадией manual/external, без выдуманного sessionId | `RemoteBridgeProbe`: настоящие execute, сокращённый таймаут 2 с, сохранение списка/файлов/Ready и маршрута после 2,2 с |
| R2 | Синхронная проверка mediaKey, ссылки на кеш, sourceId, hash, fileId до замены операции/плеера; известный отсутствующий ID файла отклоняется сразу. Успешная/просроченная операция удаляется из pendingPlay. Закрытие действующего плеера выполняет только сборщик валидного навигационного запроса | execute неверных releaseId/fileId, действующий Media3 продолжает играть; две валидные команды — первая cancelled, в очереди последняя |
| R3 | `trackId = null` выключает текстовые дорожки через PlaybackController; кодек сохраняет явный null в канонической команде subtitles | Новая общая fixture v1 и её golden round-trip; execute и фактический disabledTrackTypes Media3 |
| R4 | После метаданных общий `EpisodePlan` выбирает episodeRefs, однозначная привязка сохраняется, список передаётся в TorrentSelection и PlaybackTarget | execute play.release для S01E03/file17 в паке, затем история эпизода и следующий S01E04 через library.continue |
| R5 | Инспекция получает отдельную аренду в `TorrentSessionHolder`; общий учёт по infohash сохраняет обязанность DROP до последней аренды. Состав раздачи не держит launchLock; ошибка close обрабатывается повторами holder и не подменяет готовый ответ | execute releases.files, затем foreground open той же раздачи до ответа инспекции; закрытие только после финальной аренды; два юнит-теста holder и прежние сценарии A45 |
| M1 / R6 | Ревизия начинается с случайного 52-битного значения, оставаясь безопасным целым JS; старая ревизия другого экземпляра не принимается | Room probe: два экземпляра репозитория, отказ старой ревизии |
| M2 / R7 | Обычный ручной Sources сохраняется в стеке; новый маршрут возвращается к той же записи при Back и выходе из плеера | Тест Navigator на идентичную запись стека, отмену подготовки и выход |
| M3 / R8 | Статусы из общего WatchStates, продолжения/новые серии из upNextOf/orderContinue и того же airing cache, метаданные/постеры как на ТВ; удаление эпизода перенесено в WatchHistory | Юнит-тесты порога/приоритета/серий; execute library.history/continue в probe |
| M4 / R9 | Один снимок истории на команду, пагинация до проекции; языки кешируются, полное sync-чтение только для снимка профилей; команды плееру без Room write-транзакции. Статистика торрента опрашивается только при наличии подписчика backend.events | Проверка кода; probe считает обращения stats до подписки, во время и после отмены |
| M5 / R10 | Регрессионные сценарии вызывают execute настоящего RemoteBackendImpl, Room, TorrentSelection, TorrentSessionHolder и Media3, а не имитацию backend. Каждый ответ и события тестового backend проходят кодек A50 и проверку отсутствия локаторов/входных секретных полей | RemoteBridgeProbe + общие fixture-тесты A50; JVM-тесты вспомогательных границ остаются дополнением |
| R11 | ID раздачи связан с mediaKey; hash, полученный из метаданных .torrent, сохраняется для проверки play.release | Код и execute поиска/файлов/запуска |
| R12 | CancellationException от смены поколения профиля превращается в PROFILE_CHANGED; внешняя отмена продолжает пробрасываться | Код; существующая Room-проверка смены профиля |
| R13 | После подтверждённой мутации нет повторной проверки, которая могла бы заменить успешный результат на PROFILE_CHANGED | Код; execute CRUD/markWatched |
| R14, частично | Буферизация не выглядит паузой; play/pause/seek без экземпляра Media3 возвращают applied=false; KDoc перенесён к clearPin | Код; Media3 probe |

## Доделка после самопроверки

Исполнитель выше остановлен лимитом после коммита `35ba827`; продолжение перепроверило его по коду и исправило найденное. Дефекты найдены чтением кода, на прежней сборке отдельно не воспроизводились.

| Где | Дефект | Изменение | Проверка |
| --- | --- | --- | --- |
| R1 | «Назад» во время подготовки запуска с телефона возвращал список файлов, а наблюдатель операции сразу закрывал его | ТВ не трогается; `NOT_FOUND` только если файла нет в раздаче, список файлов остаётся | execute в `RemoteBridgeProbe`: оба случая |
| R1 / R2 | Повторная композиция экрана раздач заново выбирала раздачу `play.release` и перезапускала подготовку | Выбор выполняется один раз на операцию | Повторный `observePreparation`: тот же `Ready` |
| R4 | Раздача с одним видео получала пустой список серий вместо привязки, которую делает ТВ; выбор из пака перезаписывал уже сохранённую привязку, а сбой записи ронял запуск | Для одного видео решает экран раздач (`singleFileEpisode`); записывается только новое соответствие, сбой записи не мешает просмотру | probe: один файл → `playbackEpisodes == null`; пак → прежние проверки |
| M2 | Оставленный в стеке ручной список держал торрент, который новый запуск у него забирал: после «Назад» вместо списка была бы ошибка | `TorrentSelection.detach` освобождает торрент и сохраняет список файлов; вызывает shell, когда `openFromRemote` оставил список | JVM `TorrentSelectionTest`, `PlayCommandsTest`; сам вызов из shell на эмуляторе **не проверен** |
| R14 | `PIN_LOCKED.retryAfterMs` всегда 30000 мс | Остаток блокировки из `ProfilePins`; число попыток и длительность не менялись | `ProfilesCommandsTest`, execute в probe |

Ограничения: `fileId` ещё не инспектированной раздачи проверить синхронно нельзя — неверный ID выясняется после метаданных, когда прежний просмотр уже остановлен. Запись соответствия при `play.release` не сверяет серию со списком серий каталога (список файлов ТВ при загруженном каталоге предлагает её уточнить). После слияния main настройки A53 живут в отдельном `AppContainer.remoteSettings`; мост по-прежнему отвечает `UNSUPPORTED` на `settings.*`, `secret.*`, `sync.connect`, `search.servers.*` — объединение backend не входило в задачу.

| Проверка доделки, 2026-11-30 | Результат | Время |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` после merge main `20091d4` | exit 0, BUILD SUCCESSFUL; всего 732 тестов, 0 падений, 0 ошибок, 4 пропущено; `app-tv` 460, из них remote 29 | 1 мин 27 с |
| `am instrument -w …/app.plasmatv.tv.remote.RemoteBridgeProbe` на `tv34`, `emulator-5588` | exit 0, OK; [вывод](review-probe.log) | 49 с |
| `…/app.plasmatv.tv.remote.settings.RemoteSettingsProbe` там же (проверка слияния) | exit 0, PASS | 15 с |

Эмулятор запущен с `-avd tv34 -read-only -no-snapshot-save -no-window -port 5588` и после прогона остановлен `emu kill`. Замена идущего просмотра в настоящем `PlaybackScreen`, живые TorrServer / TMDB / поиск и внешний плеер не проверены; аппаратные пункты → A02, не проверено.

## Проверки и ограничения

Все проверки — 2026-11-30. Команды используют JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Media3 1.11.1, Room 2.8.5; эмулятор tv34 / emulator-5588, Android emulator 37.2.13.0. Чужие emulator-5590 и emulator-5592 не затрагивались.

Промежуточные результаты сохранены явно: compileDebugKotlin прошёл за 35 с, первый assemble/unit прогон — за 24 с; следующий assemble/unit прогон — 17 с. Новая явная null-fixture сначала выявила канонизацию null (1 падение A50), затем исправлен ProtocolCodec. Первый расширенный probe за 30,51 с прошёл R1/R2/R4/R5, но упал на преждевременном чтении UI-флага выключения субтитров; проверка заменена на реальный параметр Media3. Ещё один прогон выявил неверное имя метода в тесте и отсутствие автоматической watched-отметки в синтетическом эпизоде; оба тестовых входа исправлены. Полный test/assemble/lint после этого прошёл за 9 с. Последующий lint упал внутри ExperimentalDetector на локальном data class (59 с); тип вынесен на уровень класса, детектор не отключался.

| Итоговая проверка | Результат | Время |
| --- | --- | --- |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest test :app-tv:lintDebug` после исправления lint (`/tmp/a52-review-pass.log`) | exit 0, BUILD SUCCESSFUL | 2 мин 38 с |
| Та же команда после merge 65d9cf3 (`/tmp/a52-review-final.log`) | exit 0, BUILD SUCCESSFUL; app-tv: 427 тестов, в том числе 21 remote, без ошибок | 1 мин 9 с |
| `adb -s emulator-5588 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.RemoteBridgeProbe` (`/tmp/a52-review-probe2.log`) | exit 0, RemoteBridgeProbe OK | 55,06 с |
| Повтор той же команды после merge 65d9cf3 | exit 0, RemoteBridgeProbe OK; [полный вывод](review-probe.log) | 36,50 с |
| Финальный assembleDebug / assembleDebugAndroidTest / test / lintDebug после merge e9a2905 (`/tmp/a52-review-main-final.log`) | exit 0, BUILD SUCCESSFUL; app-tv: 440 тестов, 21 remote, без ошибок | 3 мин 50 с |
| Финальный RemoteBridgeProbe после merge e9a2905 (`/tmp/a52-review-main-probe.log`) | exit 0, RemoteBridgeProbe OK; обновлённый полный вывод приложен | 59,30 с |
| `python3 docs/agents/check-links.py docs/15-phone-remote.md docs/checks/a52-remote/review-fixes.md`, `git diff --check` | exit 0 | <1 с |

Свой эмулятор запущен `$ANDROID_HOME/emulator/emulator -avd tv34 -read-only -no-snapshot-save -no-window -port 5588`, `sys.boot_completed=1`. APK установлены через `adb -s emulator-5588 install -r` (оба `Success`, exit 0). Реальные внешние сервисы и запуск отдельного Android-приложения плеера не проверены: внешний сценарий моделируется реальной настройкой playerPackage и Ready той же TorrentSelection, с коротким таймаутом ответа. Физический ТВ, HDR/DV/AFR, аппаратное декодирование и читаемость с дивана → A02, не проверено. Профилирование под сетевой нагрузкой и API 28 отдельно не выполнялись.

[Скриншот tv34 до доделки](review-preparation-tv34.png) выгружен из probe через `adb -s emulator-5588 exec-out run-as app.plasmatv.tv.debug cat cache/remote-preparation.png`: существующий экран ошибки подготовки и видимый фокус. Вёрстка не менялась, новый геометрический замер относительно макета не выполнялся. После выгрузки свой emulator-5588 остановлен `adb -s emulator-5588 emu kill` (exit 0); emulator-5590 не затрагивался.

Изменены: `remote/RemoteBackendImpl.kt`, `RemoteOperations.kt`, `RemoteNavigationRequests.kt`, новый `RemoteWatchSnapshot.kt`; `data/profile/ProfileRepository.kt`, `data/history/WatchHistory.kt`, `playback/TorrentSessionHolder.kt`; `ui/PlasmaShell.kt`, `ui/navigation/Navigator.kt`, `ui/files/TorrentSelection.kt`; `RemoteBridgeProbe` и тесты holder/remote; кодек A50 и новая общая fixture subtitles-off; спецификация 15 и этот отчёт. Остальные файлы main пришли слиянием, не являются правками A52.

## W8: повторное ревью, 2026-11-30

Замечания — [W8-a52](../../agents/reviews/W8-a52.md). Влит main (`0e4b20d`, перед финальными проверками — ещё документ исследования движка). Разделы выше описывают прежнее состояние: ограничение «неверный `fileId` выясняется после остановки просмотра» и непроверенная замена просмотра через настоящий `PlaybackScreen` закрыты здесь.

| Замечание | Изменение | Проверка |
| --- | --- | --- |
| W8-1 (остаток R2) | `play.release` для ещё не инспектированной раздачи сначала читает состав под инспекционной арендой внутри операции (стадия `metadata`). Нет такого `fileId`, это не видеофайл или движок недоступен → ошибка операции; запрос навигации не публикуется, прежняя подготовка и просмотр не трогаются. Аренда держится до конца подготовки, воспроизведение подхватывает тот же торрент. Прежняя подготовка отменяется только проверенным запуском; из проверенных побеждает принятый последним | `RemoteBridgeProbe`: `checkedBeforeTakeover` и `replacement` через execute |
| W8-2 | Исправлено в main | `pnpm --dir remote-web test` |
| Мелкое: рост `startedReleases` | Ограничен 128 последними операциями | Код |
| Замена настоящего `PlaybackScreen` | Только тестовый код: `RemoteStandServer` — loopback-замена прокси TMDB, Jackett и TorrServer; backend, поиск, `TorrServerEngine`, shell, экран раздач, `PlaybackScreen` и Media3 боевые | Неверный и невидео `fileId` не прерывают идущий плеер (позиция растёт); `play.release` неинспектированной и инспектированной раздачи заменяет плеер; старый плеер освобождён, его торрент сброшен один раз; новый торрент добавлен один раз; старый `sessionId` → `STALE_PLAYBACK_SESSION`; `stop` сбрасывает торрент |

Негативный контроль: новый probe на прежнем `RemoteBackendImpl` (`HEAD` до правки, фаза замены переставлена первой) упал с `Rejected play stopped the playback` — W8-1 воспроизведён на эмуляторе. После восстановления исходников фаза проходит.

| Проверка W8, 2026-11-30 | Результат | Время |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug --rerun-tasks` | exit 0; 756 тестов, 0 падений и ошибок, 4 пропущено; `app-tv` 470, из них remote 29 | 107 с |
| `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | exit 0, BUILD SUCCESSFUL | 20 с (инкрементально) |
| `pnpm --dir remote-web test` (Node 24.15.0, pnpm 12.5.1) | exit 0; 7 файлов, 160 тестов | 10 с |
| `RemoteBridgeProbe`, `tv34`, `emulator-5588`, три прогона подряд | exit 0, OK ×3; [вывод последнего](review-probe.log) | 42, 59, 64 с |
| `RemoteSettingsProbe` там же | exit 0, PASS | 9 с |

Эмулятор запущен с `-avd tv34 -read-only -no-snapshot-save -no-window -port 5588` и остановлен `emu kill`; чужой `emulator-5592` не затрагивался. Медиа стенда — только звук (WAV): смена видеодекодера и кадр не проверены, на [снимке](review-replacement-tv34.png) после замены — стартовая заставка настоящего `PlaybackScreen`. Живые TorrServer / TMDB / поиск, внешний плеер и освобождение торрента ручного списка из shell не проверены; аппаратные пункты → A02, не проверено.
