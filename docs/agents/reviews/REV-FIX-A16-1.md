# REV-FIX-A16-1 — ревью правок по встроенному движку

Дата: 2026-12-07. Объект: `6af008a..081be68` (правки FIX-A16-1, автор codex; пин v0.1.8 — координатор), ветка `contributor/review-embedded-engine-a16`, ревью выполнено на `contributor/review-fix-a16-1` (тот же commit). Основание: [REV-A16-1](REV-A16-1.md), [отчёт автора](../reports/FIX-A16-1.md). Рецензент: claude `claude-sonnet-5-5`.

## 1. Вердикт

**Merge после правок.** F1–F4 закрыты, проверка SHA-256 работает, релизный AAR v0.1.8 проходит пробу на tv34; блокирует только N1: после пина `081be68` инструкции в `AGENTS.md` и README модуля ведут к падающей сборке ТВ.

## 2. Закрытие F1–F4

| Находка | Статус | Чем подтверждено |
| --- | --- | --- |
| F1 (P1): таймаут метаданных давал `Timeout` и текст про TorrServer | закрыта | `EmbeddedEngineClient.kt:57-68`, `EmbeddedBackend.kt:154-162`; tv34: `metadata_timeout_error=MetadataTimeout`, 3006 мс; мутации M1, M4 падают. Тексты UI тестами не защищены → N3 |
| F2 (P1): чистый checkout падал на `Input file does not exist`, `AGENTS.md` молчал | закрыта; остаток → N1 | Без AAR тесты остальных модулей проходят; без кеша с `--offline` — `nuvio-engine v0.1.8 is not cached`; онлайн-сборка сама загрузила AAR |
| F3 (P2): payload оставался на диске, квоты и upload по умолчанию | закрыта | `EmbeddedEngineService.kt:49-56`, `EmbeddedBackend.kt:39-44`, [политика](../../06-torrents.md#сессия-и-поток); tv34: `cache_released=true`, подложенный каталог-сирота удалён при старте. Квоты предварительные (Q3), замеров нет |
| F4 (P2): клиент и сервис без тестов, выживали M6/M7 | закрыта | 16 тестов в `:engine:embedded`; M6 и M7 из REV-A16-1 теперь падают; `shared_route_closed=true` на tv34. Настройки режима и порта по-прежнему без тестов (в критерии исправления не входили) |

## 3. SHA-256 с нулевым пином дал код 0: причина

**Проверка SHA-256 есть и работает. `plasma.engineAarSha256` читается только вместе с `plasma.engineAar`** (`gradle/embedded-engine.gradle.kts:82`: `expectedSha = if (overridePath == null) releaseSha else { overrideSha ?: … }`). Переопределение в `local.properties` было закомментировано, поэтому нули молча отброшены, а релизный AAR сверен с релизным пином и совпал. Кеш по ключу и configuration cache ни при чём: правку `local.properties` Gradle замечает (`configuration cache cannot be reused because file 'local.properties' has changed`).

Защита релизного пина от `-P` — разумное поведение, это не обход проверки. Доказательство в копии `git archive HEAD` без `local.properties`, команда `./gradlew resolveEmbeddedEngineAar` с указанными добавками (`Z` — 64 нуля):

| № | Условие | Код | Время | Вывод |
| --- | --- | --- | --- | --- |
| S0 | пустой кеш, онлайн | 0 | 44,58 с | `Downloading nuvio-engine v0.1.8`; `sha256sum` кеша = пин `bbd8fb91…` |
| S1 | `--rerun-tasks -Pplasma.engineAarSha256=Z` (случай координатора) | 0 | 0,66 с | свойство проигнорировано |
| S2 | `-Pplasma.engineAar=<ENG-3> -Pplasma.engineAarSha256=Z` | 1 | 0,68 с | `SHA-256 mismatch` |
| S3 | `-Pplasma.engineAar=<ENG-3>` без SHA | 1 | 0,68 с | `SHA-256 mismatch` (ожидается релизный `bbd8…`) |
| S4 | ENG-3 с его SHA `4bdbf029…` | 0 | 0,67 с | — |
| S5 | к кешированному релизному AAR дописан байт (два запуска) | 1, 1 | 0,77 / 0,43 с | `SHA-256 mismatch` |
| S6 | `sha256=Z` в `gradle/engine.properties` | 1 | 46,20 с | повторная загрузка, `SHA-256 mismatch`, файл в кеш не положен |
| S7 | пин записан заглавными буквами | 1 | 0,62 с | `SHA-256 pin … is pending` (см. N5) |

## 4. Находки

### N1. P1 | ПОДТВЕРЖДЕНО | `AGENTS.md:56`; `engine/embedded/README.md:19, 24, 27-28`; `docs/10-roadmap.md:124`

Сценарий: агент или разработчик следует `AGENTS.md` («Пока пин ждёт релиза, для сборки ТВ используйте локальный ENG-3») или примеру README и пишет `plasma.engineAar=…/nuvio-engine-android-eng3.aar`.
Результат: `:resolveEmbeddedEngineAar FAILED`, `SHA-256 mismatch` (S3): после `081be68` локальный файл сверяется с SHA релиза v0.1.8. README обещает обратное («до выхода v0.1.0 — SHA-256 ENG-3»), дорожная карта пишет «пин ждёт релиза v0.1.0». Такая строка сейчас реально стоит в `local.properties` worktree `w12-a16`.
Защита автора: тексты были верны на момент `eab9491`; `081be68` менял только пин. Не опровергает: ветка в целом противоречит себе, а `AGENTS.md` нормативен.
Исправить: убрать оговорки про ожидание релиза и ENG-3 как рабочий путь; указать, что локальному AAR нужен `plasma.engineAarSha256`; версия — v0.1.8.

### N2. P2 | ПОДТВЕРЖДЕНО | `engine/embedded/README.md:31-45`

Происхождение описывает не тот артефакт, что попадает в APK. README: рецепт ENG-3 из `bf5f1e89…`, OpenSSL 3.5.9. Релиз v0.1.8: `build-results.json` — source commit `e9184009a7f0214aec1091546cb69383c1c1f79a`, две идентичные сборки; `strings` `.so` и notices внутри AAR — OpenSSL **3.5.10**, libtorrent 2.0.16. `NuvioEngine.version` при этом отвечает `0.1.7`, так что по runtime релиз не опознать. `AGENTS.md` требует фиксировать происхождение native-артефактов и воспроизводимость до распространения. Там же «двойная побитовая воспроизводимость — незакрытая проверка» расходится с `identical: true` в релизе.
Исправить: записать commit релиза, версии и ссылку на `build-results.json`.

### N3. P2 | ПОДТВЕРЖДЕНО | `app-tv/.../ui/UserMessages.kt:52-59`; `EmbeddedTimeoutProbe.kt:31`

Мутация M8: удалена вся ветка `is EmbeddedEngineException` → `:engine:embedded` и `:app-tv` тесты зелёные. Встроенный движок снова показывал бы «TorrServer недоступен…» на `Unreachable`/`Timeout` — пользовательская половина F1. Проверка `"TorrServer" !in text` в probe этого не ловит: для `MetadataTimeout` обе ветки берут один и тот же `torrentFileMessage`, где TorrServer нет.
Исправить: JVM-тест на `toUserMessage()` для `EmbeddedEngineException` с `Unreachable`, `Timeout`, `Rejected`, `SessionClosed`.

### N4. P3 | ПОДТВЕРЖДЕНО | `gradle/engine.properties:4-5`, `gradle/embedded-engine.gradle.kts:82-84`

**Fallback `eng3Sha256` удалить.** При заполненном пине ветка `releaseSha == "TODO"` недостижима (S3 ожидает `bbd8…`, не `4bdb…`). Если для следующей версии пин снова станет `TODO`, локальный AAR будет молча сверяться с SHA старой сборки ENG-3. Достаточно `overrideSha ?: releaseSha`; вместе с ней — строка свойства и фраза README (N1).

### N5. P3 | ПОДТВЕРЖДЕНО | `gradle/embedded-engine.gradle.kts:18-20, 70-72, 81-84`

Диагностика вводит в заблуждение:
- `plasma.engineAarSha256` без `plasma.engineAar` игнорируется без предупреждения (S1 — на этом и возникло подозрение координатора);
- при несовпадении локального файла сообщение предлагает «remove the damaged cached AAR at …/local/…», хотя такого файла нет: проверяется временная копия (S2, S3);
- SHA заглавными буквами (так печатает `Get-FileHash`) даёт «pin is pending» (S7).

Исправить: предупреждать о неиспользуемом свойстве; сообщение должно называть проверенный источник; регистр нормализовать или называть формат неверным.

### N6. P3 | ПОДТВЕРЖДЕНО | `EmbeddedBackend.kt:43`; `EmbeddedEngineService.kt:50`

Связка очистки кеша не покрыта JVM-тестами: удаление `payloadCache.remove(...)` (M6) и `payload.clear()` (M7) оставляет `./gradlew` зелёным; `EmbeddedPayloadCacheTest` проверяет только сам класс. Очистку при старте не проверяет и probe (я проверил вручную, раздел 5).

## 5. Прогоны

| Команда / действие | Код | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` (без `local.properties`, без кеша AAR) | 0 | 93 с | загружен v0.1.8; 200 задач, 105 из build cache |
| то же + `:app-tv:assembleDebugAndroidTest --rerun-tasks --no-build-cache` | 0 | 93 с | 234 задачи выполнены; XML: 826 тестов, 0 падений, 0 ошибок, 4 пропуска; lint 0 ошибок, 39 предупреждений, 1 hint; APK 167 557 534 байт |
| копия без кеша AAR: `--offline --no-build-cache test -x :app-tv:test -x :engine:embedded:test` | 0 | 21,09 с | 64 задачи выполнены, `resolveEmbeddedEngineAar` в логе нет |
| там же `--offline --no-build-cache :core:model:test :engine:torrserver:test` | 0 | 0,90 с | задачи актуальны после предыдущего прогона; AAR не запрашивался |
| там же `--offline --no-build-cache test` и `:app-tv:assembleDebug` | 1, 1 | 3,49 / 1,22 с | `nuvio-engine v0.1.8 is not cached` |
| `gh release view v0.1.8 --repo plasma-media/nuvio-engine` | 0 | — | не draft; digest AAR = пин; приложены лицензии, notices, `build-results.json` |
| `python3 docs/agents/check-links.py` (AGENTS, README×2, 06, 10, 11, отчёт автора) | 0 | — | — |

Чистый `GRADLE_USER_HOME` не использовался: кеш AAR лежит в проекте (`.gradle/embedded-engine/`), копия `git archive` без него с `--offline` проверяет ту же независимость.

### tv34, `-read-only -no-snapshot-save -no-window -no-audio -port 5600`, API 34 x86, AAR v0.1.8

Установлены оба APK, `pm clear` на read-only экземпляре, сид `engine/embedded/test-fixture.py`.

| Действие | Результат |
| --- | --- |
| до запуска создан `cache/torrent-engine/payload/ffff…/x`; `EmbeddedEngineProbe` | `INSTRUMENTATION_CODE: -1`, 5,9 с: `range`, `playback_seek`, `a45_drop`, `torrent_file`, `shared_route_closed`, `cache_released` = true; `version=0.1.7`; после — payload пуст (сирота удалён), `dumpsys` services `(nothing)` |
| `EmbeddedTimeoutProbe` | `-1`, 6,3 с: `MetadataTimeout`, 3006 мс; `close_after_cancelled_wait_ms=28` (в REV-A16-1 на ENG-3 — 2026) |
| `am force-stop` во время `EmbeddedEngineProbe` | остались payload и `resume/<hash>.resume` |
| следующий запуск движка с другой раздачей | старый payload удалён и в снимке во время сессии не появился; `.resume` остался |
| повторный `EmbeddedEngineProbe` той же раздачи | все признаки true, 6,8 с; payload и `.resume` удалены |
| `adb emu kill`, остановка сида | `adb devices` пуст, порты 5688/5690 свободны |

## 6. Мутации (по одной, откат `git checkout`)

| № | Мутация | Результат |
| --- | --- | --- |
| R6 | M6 из REV-A16-1: убран `entries.remove(infoHash)` в `close` | упал `duplicateHashSharesPendingAddAndLastCloseDrops` |
| R7 | M7 из REV-A16-1: `checkOpen` игнорирует `closed` | упал тот же тест |
| M1 | `guarded` не пробрасывает `CancellationException` отдельно | упали 4 теста, в т.ч. `GuardedOuterTimeoutProofTest` |
| M2 | отменённый `open` не закрывает позднюю сессию | упал `cancellingOpenClosesLateServiceRegistration` |
| M3 | отменённый `prepare` закрывает сессию вместо маршрута | упал `cancellingPrepareStopsOnlyLateRoute` |
| M4 | клиент даёт `Timeout` вместо `MetadataTimeout` | упал `metadataDeadlineDoesNotCloseSessionOrCaptureCallerTimeout` |
| M5 | последний `close` не гасит движок | упали 2 теста `EmbeddedServiceSessionsTest` |
| M6 | `NuvioNative.remove` не удаляет payload | **ВЫЖИЛА** (JVM; на эмуляторе под мутацией не гонялась) |
| M7 | нет `payload.clear()` перед стартом | **ВЫЖИЛА** |
| M8 | убрана ветка `EmbeddedEngineException` в `toUserMessage` | **ВЫЖИЛА** |
| M9 | неудачный `open` не гасит движок | упал `failedStartupReleasesForegroundAndCanRetry` |

## 7. Визуальная проверка

Не выполнялась: дифф FIX-A16-1 меняет только тексты состояний ошибок; скриншоты этих состояний не снимались, длина строк на экране не проверена.

## 8. Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| 826 тестов, 4 пропуска, 16 в `:engine:embedded`; lint 0/39/1 | совпало |
| M6/M7 теперь падают | совпало |
| Ветки mismatch, offline без кеша и с кешем | совпало по поведению (повторено на v0.1.8) |
| Probe tv34 и timeout probe | воспроизведено на v0.1.8 (автор — на ENG-3) |
| «Текст ошибки не содержит TorrServer» | верно, но проверка не различает ветки (N3) |
| «Пин ждёт релиза v0.1.0», первый download открыт | устарело: пин v0.1.8, загрузка проверена (S0) |

`docs/11` и `AGENTS.md`: решение 2026-12-07 о поставке AAR согласовано с `docs/06` и кодом, ссылки целы; расхождения в `AGENTS.md` — N1.

## 9. Вопросы и вне объёма

Вопросы:
- Запись «2026-12-07, владелец» в `docs/11-decisions.md` — подтверждение самого решения владельцем по репозиторию проверить нечем.
- `.resume` раздачи, прерванной убийством процесса и больше не открытой, остаётся в `filesDir/torrent-engine`; предел накопления не задан.

Вне объёма: `docs/06-torrents.md` Q3 ссылается на «открытый п. 7» реестра, а Q7 в `docs/11` — про поиск (ссылка старше диффа).

## 10. Что не проверено

Физический ТВ, ARMv7 runtime, HDR/DV/AFR → A02, не проверено. PSS и квоты, переполнение диска, UPnP/NAT-PMP на роутере, переключение на внешний TorrServer в приложении, UI-скриншоты, побитовая пересборка форка (принят `build-results.json` релиза), сборка на Windows/macOS. Изменения, пришедшие из `main` через `4201bd4`, не ревьюировались.
