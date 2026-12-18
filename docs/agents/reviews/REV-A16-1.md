# REV-A16-1 — ревью встроенного движка (A16-1)

Дата: 2026-12-07. Объект: `contributor/w12-a16`, коммит `91a0b5a` (автор codex; ветка ревью `contributor/review-embedded-engine-a16` стоит на нём же, merge main не делался). Контракт: строка A16 в [дорожной карте](../../10-roadmap.md) (файла `A16-1.md` в `docs/agents/tasks/` нет; есть только `A16-research.md`), [отчёт автора](../../checks/A16-1.md), [исследование](../../research/embedded-torrent-engine.md), [торренты](../../06-torrents.md). Рецензент: claude `claude-sonnet-5-5`.

## 1. Вердикт

**Merge после правок.** Архитектура (сервис-владелец JNI, loopback-only HTTP, refcount по infohash, NonCancellable-восстановление ресурсов) собрана аккуратно, эмуляторный сценарий воспроизведён. Блокируют два дефекта: таймаут метаданных отдаёт не тот код ошибки (и пользователь видит текст про TorrServer) и сборка любого чистого checkout падает без локального AAR, а `AGENTS.md` об этом молчит. Конфликт с `main`: `git merge-tree` показывает один — `docs/10-roadmap.md` (строка A16); остальное сливается автоматически.

## 2. Критерии приёмки

Берутся из строки A16 дорожной карты в части A16-1.

| Пункт | Статус | Где / чем подтверждено |
| --- | --- | --- |
| Путь A03 без внешнего сервера на tv34 | выполнено | Мой прогон `EmbeddedEngineProbe`: `range`, `playback_seek`, `a45_drop`, `torrent_file` = true, код `-1` |
| Contract tests open/metadata/prepare/close/отмена | частично | `EmbeddedBackendTest` (8 тестов, fake native). Клиент `EmbeddedTorrentEngine`, сервис, `NuvioNative` JVM-тестов не имеют → F1, F4 |
| Contract tests ошибки | нет | Клиентская карта ошибок не тестируется; дефект F1 |
| Range / seek | выполнено (только emulator) | Probe: Range 16–47 → 206/32 байта, seek на 20 с; в JVM-набор не входит |
| Движок в процессе приложения внутри сервиса | выполнено | `EmbeddedEngineService.kt`, манифест `exported=false`; `dumpsys`: `isForeground=true`, `types=00000002` (mediaPlayback) |
| HTTP только 127.0.0.1 | выполнено | `/proc/net/tcp` во время probe: HTTP `0100007F:AC1F` (127.0.0.1); `0.0.0.0:5689` — порт BitTorrent. `NuvioNative.prepare` дополнительно проверяет `host == 127.0.0.1` |
| Внешний TorrServer остаётся режимом | выполнено (по коду) | `AppContainer.kt:315-316`, `SettingsScreen.kt`; переключение на эмуляторе мной не проходилось |
| Остановка сессий/сервиса при выходе | выполнено | Probe `a45_drop`; после probe `dumpsys` без `ServiceRecord`; `ss`-срез: порт 5689 исчезает между сессиями |
| PSS / кеш / квоты | нет | Автор признаёт; см. F3 |
| ABI и размер APK | выполнено | Сырые `.so` совпали: arm64 11 204 448, v7a 7 651 800, x86 10 987 516, x86_64 11 691 424 |
| SHA-256 AAR, версии, лицензия, notices | частично | SHA файла = pin; в `.so` строки `libtorrent/2.0.16.0`, `OpenSSL 3.5.9`; лицензии в `META-INF` APK. CI-сборка и двойной SHA — не сделаны (автор признаёт) |
| Три патча форка с тестами в форке | вне диффа | Не проверялось; только прочитан `docs/reports/ENG-3.md` форка |
| ADR | нет | Не в диффе |
| ARMv7 / Google TV, 4K HDR | → A02, не проверено | — |

## 3. Находки

### F1. P1 | ПОДТВЕРЖДЕНО | `EmbeddedTorrentEngine.kt:38-50, 90-103`; `EmbeddedBackend.kt:140-142`

Сценарий: раздача без пиров, `session.awaitMetadata(3 с)`.
Результат: `TorrentEngineException(Timeout)`, а не `MetadataTimeout` (контракт `TorrentEngine.kt:33`). `call()` оборачивает ожидание Binder в `guarded`; тот ловит любой `TimeoutCancellationException`, в том числе внешний `withTimeoutOrNull(timeout)` из `awaitMetadata`, и подменяет его на `Timeout`. Исключение вместо `null` проходит мимо `?: throw MetadataTimeout`. Таймер клиента стартует раньше серверного, поэтому срабатывает всегда он.
Следствие в UI: `UserMessages.kt:53` показывает «TorrServer не ответил вовремя. Проверьте, что сервер включён и телевизор в той же сети.» вместо `UserMessages.kt:59` «Раздача не отвечает… нет пиров». Встроенный движок ссылается на сервер, которого нет.
Опровергнуть защиту автора («timeout всё равно ошибка») не удалось: коды различаются по смыслу и тексту.
Свидетельство:
- emulator, `EmbeddedTimeoutProbe` (коммит `2ac179d`): `metadata_timeout_error=Timeout`, `metadata_timeout_ms=3002`;
- JVM, `GuardedOuterTimeoutProofTest` без `@Ignore`: `AssertionError: outer timeout must produce null (-> MetadataTimeout), got TorrentEngineException(Timeout)`.

Исправить: таймаут ожидания метаданных на клиенте даёт `MetadataTimeout`; `guarded` не переписывает чужую отмену (внешний таймаут); клиентский слой покрыт тестом ошибок. После исправления снять `@Ignore` с доказательного теста.

### F2. P1 | ПОДТВЕРЖДЕНО | `engine/embedded/build.gradle.kts:18-31`, `app-tv/build.gradle.kts:173-176`, `AGENTS.md` (раздел «Команды»)

Сценарий: чистый checkout (или чужой worktree) без `plasma.engineAar`, команда `./gradlew :engine:embedded:testDebugUnitTest` (то же для `./gradlew test`, `:app-tv:assembleDebug`, они зависят от `preBuild`).
Результат: `Task :engine:embedded:verifyEngineAar FAILED … Input file does not exist … 'missing-nuvio-engine.aar'`, `BUILD FAILED`. Дружелюбное сообщение `Set plasma.engineAar in local.properties` недостижимо: `@InputFile` падает раньше `check(...)`. `AGENTS.md` (предусловия и команды) не обновлён; упоминание есть только в корневом `README.md` и README модуля. После слияния в `main` стандартные команды из `AGENTS.md` перестанут работать у всех остальных агентов, пока те не найдут путь к AAR вне репозитория.
Защита автора: AAR сознательно вне git, это решение владельца и документировано в README. Не опровергает: ломается весь `test`, не только модуль, а правило проекта «документы обновлять согласованно» нарушено в самом нормативном файле.
Исправить: описать предусловие и способ получения AAR в `AGENTS.md`; сообщение об отсутствии файла должно быть понятным (без `Input file does not exist`); решить (с владельцем), как собирают без AAR CI и параллельные worktree.

### F3. P2 | ПОДТВЕРЖДЕНО | `EmbeddedEngineService.kt:64`; `docs/06-torrents.md:97`

Сценарий: probe воспроизвёл 45-секундное видео, все сессии закрыты (`close` + shutdown).
Результат: `run-as … du` показывает `10324 KiB` в `cache/torrent-engine/payload/<infohash>/fixture` после остановки движка. `NuvioEngineConfig` создаётся только с `data/cache/port/mapping`; остальное — умолчания форка: диск-кеш 2 ГиБ, память 64 МиБ, `uploadMode=Unlimited`. Политика удаления временных данных нигде не записана (README модуля, отчёт), квоты не выбраны по замеру.
`docs/06-torrents.md:97` требует: квоты по замерам, «политика удаления временных данных должна быть явной», раздача после выхода — не R1. Раздача после выхода не происходит (движок останавливается), остаётся кеш на диске.
Защита автора: кеш ограничен 2 ГиБ, Q3 открыт, PSS/квоты автор указал как непроверенные. Принимается частично: дефолт 2 ГиБ принят молча, а не как явное решение.
Исправить: явно записать (и закрепить в конфиге) квоту и политику очистки (при последнем `close` / при старте) и upload-режим; проверить на tv34.

### F4. P2 | ПОДТВЕРЖДЕНО | `EmbeddedBackendTest.kt`; `EmbeddedEngineProbe.kt:79`

- Клиент `EmbeddedTorrentEngine`, сервис `EmbeddedEngineService`, `NuvioNative`, настройки режима/порта (`SettingsRepository`, `AppContainer`) не имеют ни одного JVM-теста (`grep` по `app-tv/src/test`, `engine/embedded/src/test`: упоминания только в `EmbeddedBackendTest`). Дефект F1 живёт ровно в непокрытом слое.
- Мутации M6 и M7 (раздел 5) выжили: тест не проверяет удаление записи после последнего `close` и отказ использования закрытой общей сессии.
- Эмуляторная проверка «после A45 release URL недоступен» принимает `IOException`: движок гасится вместе с последней сессией, поэтому проверка не отличает инвалидацию маршрута от остановки сервера. Сценарий «закрыта одна из двух сессий — URL закрытой недоступен, вторая играет» не проверен.
- Probe не входит в `./gradlew test` и проверяет только счастливый путь; ошибки, отмена в полёте, таймаут метаданных — нет.

Исправить: добавить клиентские JVM-тесты (fake `IEngine`/ `Context`-независимый слой) для карты ошибок, таймаута метаданных, отмены `open`/`prepare`; тест на удаление записи и закрытую общую сессию.

## 4. Прогоны

| Команда | Код | Время / вывод |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug -Pplasma.engineAar=…/nuvio-engine-android-eng3.aar` | 0 | 40 с, `BUILD SUCCESSFUL`, 200 задач (91 выполнено, 109 из кеша — часть `test` из кеша). XML: 809 тестов, 0 fail, 4 skipped — совпало с отчётом автора |
| `./gradlew :engine:embedded:testDebugUnitTest --rerun` (после каждой мутации) | см. раздел 5 | 8 тестов `EmbeddedBackendTest`, без мутаций 0 fail |
| `./gradlew :engine:embedded:testDebugUnitTest` без `-Pplasma.engineAar` | 1 | 0,7 с, `Input file does not exist` (F2) |
| `./gradlew :engine:embedded:verifyEngineAar -Pplasma.engineAar=<копия AAR + "tampered">` | 1 | 0,7 с, `ENG-3 AAR SHA-256 mismatch` — совпало |
| `./gradlew :app-tv:assembleDebugAndroidTest` | 0 | — |
| tv34, `emulator -avd tv34 -read-only -no-snapshot-save -no-window -port 5600` (serial `emulator-5600`); `python3 engine/embedded/test-fixture.py` | — | После `emu kill` эмулятор и фикстура завершены, `adb devices` пуст |
| `am instrument … EmbeddedEngineProbe` (первый запуск) | `INSTRUMENTATION_CODE: 0`, `Process crashed` | Среда: в AVD сохранена БД приложения версии 9, ветка собирает 7 (`IllegalStateException: A migration from 9 to 7 was required but not found`). Не дефект ветки (ветка отстаёт от `main`) |
| то же после `pm clear app.plasmatv.tv.debug` | `INSTRUMENTATION_CODE: -1` | 10 с: `range`, `playback_seek`, `a45_drop`, `torrent_file`, `version=0.1.7` |
| `am instrument … EmbeddedTimeoutProbe` | `-1` | `metadata_timeout_error=Timeout`, `metadata_timeout_ms=3002`, `close_after_cancelled_wait_ms=2026` (F1; закрытие после отменённого ожидания ≈ 2 с — это остановка native при последней сессии) |
| `python3 docs/agents/check-links.py` для `docs/checks/A16-1.md`, `engine/embedded/README.md`, `docs/10-roadmap.md`, `README.md` | 0 | — |

Не проверялось: время `lintDebug` отдельно, UI-скриншоты.

## 5. Мутации (`EmbeddedBackend.kt`, по одной, откат `git checkout`)

| № | Мутация | Результат |
| --- | --- | --- |
| M1 | не уменьшать `refs` при закрытии не последней сессии | упал `duplicateHashSharesPendingAddAndLastCloseDrops` |
| M2 | `stopPrepared` не вызывает `native.stop` | упал `stoppingCancelledStagedRouteKeepsPlayingTorrent` |
| M3 | не удалять закрывающуюся запись при повторном `open` | упал `reopeningAfterFailedDropDoesNotLetStaleCloseDeleteNewTorrent` |
| M4 | убрана проверка `FileNotFound` в `prepare` | упал `fileIdsAreNativeIdsAndMultipleStreamsSurvive` |
| M5 | отменённый `prepare` не останавливает native-маршрут | упал `cancelledPrepareRecoversAndStopsNativeRoute` |
| M6 | `entries.remove(infoHash)` убран из `close` | **ВЫЖИЛА** |
| M7 | `checkOpen` игнорирует `closed` | **ВЫЖИЛА** |
| M8 | убрана защита «устаревший close не трогает новую запись» | упал `reopeningAfterFailedDropDoesNotLetStaleCloseDeleteNewTorrent` |

M6: в продакшене следствие мягкое (лишний `native.remove`, статус 8 глотается), но тест этого не видит. M7: на уровне сервиса токен снимается из `sessions`, поэтому дефект не достижим, но граница backend не защищена. Оба в F4.

## 6. Визуальная проверка

Не выполнялась: скриншот экрана настроек против макета ±4 dp, длинная RU-строка («Проброс порта UPnP / NAT-PMP») и фокус не снимались (автор тоже не проверял). В диффе UI литералов `Color(0x…)`/`.dp` нет (`grep` по диффу `app-tv`).

## 7. Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| 809 тестов, 0 failures, 4 skipped | совпало |
| Отклонение AAR с другим SHA, exit 1 | совпало |
| tv34 probe: Range 206, seek, a45, torrent_file; `isForeground=true` | воспроизведено (на чистых данных приложения) |
| «После A45 release прежний URL недоступен» | верно, но проверка не отличает инвалидацию маршрута от остановки сервера (F4) |
| Размер ABI (`.so` по ABI) | совпало; universal APK у меня 167 325 401 байт против 168 881 921 в `apk-size.json` — побайтно не воспроизведено, baseline не пересобирался |
| libtorrent 2.0.16, OpenSSL 3.5.9, лицензии в APK | подтверждено (`strings`, `unzip -l`) |
| «`git merge main` … Already up to date» | было верно на момент коммита; сейчас `main` ушёл вперёд, конфликт в `docs/10-roadmap.md` |
| Чего не проверено (PSS/кеш, native crash, ARMv7, UPnP) | перечислено честно; не противоречит фактам |

## 8. Вопросы и вне объёма

Вопросы (без доказательства):
- Порт 1–1023 принимается `SettingsScreen` (проверка `1..65535`): bind без root на Android, видимо, не удастся; как это проявится (ошибка создания движка или молчаливый listen-fail) и можно ли вернуть «авто» (0) пустым полем — не проверялось.
- `startForeground` вызывается из `open` без обработки: при открытии торрента с телефонного пульта, когда приложение в фоне (Android 12+), ожидается `ForegroundServiceStartNotAllowedException` → «Unreachable»; не проверялось.
- Неограниченная раздача во время просмотра (`uploadMode=Unlimited`) — подтверждает ли владелец?
- Каждое последнее `close` гасит весь native-движок (~2 с, перезапуск DHT при следующем запуске); приемлемо ли для скорости старта? Замеров нет.

Вне объёма: уведомления libtorrent/OpenSSL/Boost есть только в `META-INF` APK, в экране «О приложении» их нет (A10); воспроизводимая CI-сборка AAR (A16 общий); `stats()` берёт первый маршрут (`firstOrNull`), счётчики peers/rate null — автор указал в отчёте.

## 9. Что не проверено

Физический ТВ, ARMv7-runtime, HDR/DV/AFR → A02, не проверено. Переключение «встроенный ↔ внешний TorrServer» в работающем приложении, UI настроек (скриншот, фокус), native crash/recovery, UPnP на роутере, PSS и квоты кеша, длительный просмотр, 20 циклов вход/выход, форк nuvio-engine (три патча и их тесты), побайтная воспроизводимость сборки. Миграции Room в диффе отсутствуют.

## 10. Добавленные ревьюером файлы

- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/EmbeddedTimeoutProbe.kt` и строка в `app-tv/src/androidTest/AndroidManifest.xml` — instrumentation-доказательство F1;
- `engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/GuardedOuterTimeoutProofTest.kt` — JVM-доказательство F1, помечен `@Ignore` (падает до исправления);
- коммит `2ac179d`; код движка и приложения не менялся.
