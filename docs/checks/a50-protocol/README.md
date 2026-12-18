# A50 / A15-1 — отчёт 2026-11-30

> Исторический отчёт от 2026-11-30. Не нормативен: действуют [спецификация](../../15-phone-remote.md#протокол) и [контракт A15-1](../../agents/tasks/A15-1.md). Разделы до «Правки по ревью» описывают первую версию; перенесён из `remote/server/A50-report.md`.

Исполнимый контракт v1: чистый JVM-модуль `:remote:server`, отдельные сериализуемые
args/result DTO для 28 команд, реестр сериализаторов, кодеки конвертов, 8 событий,
20 кодов ошибок, снимки, операции, `RemoteBackend` и `ClientInfo`.
Результат долгой операции декодируется тем же сериализатором, что прямой ответ;
команда сохраняется в `OperationResult.commandType`. Секретные DTO редактируют
`toString()`, включая PIN/newPin создания, изменения и удаления профиля.
TS-типы и 100 общих UTF-8 JSON-фикстур находятся в `remote-web/` без веб-сборки.

Основание уточнения: ответ координатора на `msg_00e21552016e` — `confirmed` и
`expectedProfileRevision` только в конверте; синтетические маркеры секретов/PIN
разрешены с пометкой fixture-only. Реальных credentials нет.

Проверки JVM охватывают все JSON-деревья и регистрацию команд/событий/ошибок,
неизвестные поля, неизвестную команду → UNSUPPORTED, повреждённые/неполные запросы
→ BAD_REQUEST, UUID, Long больше Int32, редактирование строк секретов и рекурсивные
дескрипторы ответов/событий/снимков без полей secret/password/apiKey/pin/newPin/salt/pinHash.
Поле схемы `isSecret` — метаданные, значение секрета доступно только как `{ set }`.
Первый прогон выявил потерю обязательного null при round trip снимка (exit 1,
Gradle 2 с); исправлено: `profile.activeId` и `playback` — обязательные nullable-поля,
включая `playback.state`. Финальный прогон: 7 тестов, 0 падений.

## Проверки после git merge main

`git merge main` выполнен до финального коммита: fast-forward `0fb991f` → `e8cdaa5`,
exit 0. Локальная строка модуля в архитектуре сохранена через адресный stash и
восстановлена без конфликтов; stash удалён. Ниже время UTC (UTC),
длительность измерена вызывающим процессом; Gradle использовал build/configuration cache.

| Команда | Начало | Exit | Время, с | Вывод |
| --- | --- | --- | --- | --- |
| `./gradlew :remote:server:test` | 2026-11-30T04:33:52+05:00 | 0 | 4.56 | BUILD SUCCESSFUL |
| `./gradlew test` | 2026-11-30T04:33:57+05:00 | 0 | 28.58 | BUILD SUCCESSFUL |
| `./gradlew :app-tv:assembleDebug` | 2026-11-30T04:34:25+05:00 | 0 | 16.09 | BUILD SUCCESSFUL |
| `python3 docs/agents/check-links.py docs/15-phone-remote.md AGENTS.md README.md docs/04-architecture.md` | 2026-11-30T04:34:41+05:00 | 0 | 0.06 | Без ошибок, stdout пуст |
| `git diff --check` | 2026-11-30T04:34:42+05:00 | 0 | 0.01 | Без ошибок, stdout пуст |
| `./gradlew :remote:server:test (final fixtures)` | 2026-11-30T04:34:46+05:00 | 0 | 2.0 | BUILD SUCCESSFUL |

Последний `:remote:server:test` запущен после уточнения демонстрационных значений
фикстур (тип mediaKey, статистика плеера, теги/сиды/размер раздачи); сами тесты
выполнены, не UP-TO-DATE. Общий `test` после merge прошёл, включая новые тесты main.
Неблокирующий вывод: предупреждения Gradle о deprecated API; redundant cast в
существующем SourcesScreen. Предварительная APK-сборка сообщала о невозможности
strip существующих native-библиотек, финальная сборка прошла.

Инструменты: OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, serialization 1.13.0,
coroutines 1.11.0, JUnit 4.13.2, AGP 9.5.1; новых внешних зависимостей нет.

## Команда → фикстуры

Все пути ниже относительно `remote-web/fixtures/v1/`.

| Команда | Запрос | Ответ |
| --- | --- | --- |
| `catalog.browse` | `commands/catalog.browse.request.json` | `commands/catalog.browse.response.json` |
| `catalog.details` | `commands/catalog.details.request.json` | `commands/catalog.details.response.json` |
| `catalog.search` | `commands/catalog.search.request.json` | `commands/catalog.search.response.json` |
| `catalog.season` | `commands/catalog.season.request.json` | `commands/catalog.season.response.json` |
| `favorite.toggle` | `commands/favorite.toggle.request.json` | `commands/favorite.toggle.response.json` |
| `history.markWatched` | `commands/history.markWatched.request.json` | `commands/history.markWatched.response.json` |
| `history.remove` | `commands/history.remove.request.json` | `commands/history.remove.response.json` |
| `library.continue` | `commands/library.continue.request.json` | `commands/library.continue.response.json` |
| `library.favorites` | `commands/library.favorites.request.json` | `commands/library.favorites.response.json` |
| `library.history` | `commands/library.history.request.json` | `commands/library.history.response.json` |
| `play.auto` | `commands/play.auto.request.json` | `commands/play.auto.response.json` |
| `play.release` | `commands/play.release.request.json` | `commands/play.release.response.json` |
| `playback.command` | `commands/playback.command.request.json` | `commands/playback.command.response.json` |
| `profiles.clearPin` | `commands/profiles.clearPin.request.json` | `commands/profiles.clearPin.response.json` |
| `profiles.create` | `commands/profiles.create.request.json` | `commands/profiles.create.response.json` |
| `profiles.delete` | `commands/profiles.delete.request.json` | `commands/profiles.delete.response.json` |
| `profiles.list` | `commands/profiles.list.request.json` | `commands/profiles.list.response.json` |
| `profiles.switch` | `commands/profiles.switch.request.json` | `commands/profiles.switch.response.json` |
| `profiles.update` | `commands/profiles.update.request.json` | `commands/profiles.update.response.json` |
| `releases.files` | `commands/releases.files.request.json` | `commands/releases.files.response.json` |
| `releases.search` | `commands/releases.search.request.json` | `commands/releases.search.response.json` |
| `secret.clear` | `commands/secret.clear.request.json` | `commands/secret.clear.response.json` |
| `secret.set` | `commands/secret.set.request.json` | `commands/secret.set.response.json` |
| `settings.get` | `commands/settings.get.request.json` | `commands/settings.get.response.json` |
| `settings.schema` | `commands/settings.schema.request.json` | `commands/settings.schema.response.json` |
| `settings.test` | `commands/settings.test.request.json` | `commands/settings.test.response.json` |
| `settings.update` | `commands/settings.update.request.json` | `commands/settings.update.response.json` |
| `sync.connect` | `commands/sync.connect.request.json` | `commands/sync.connect.response.json` |

Дополнительно: 8 вариантов `commands/playback.command.<action>.request.json`,
8 файлов `events/`, 20 файлов `errors/`, 4 `operations/`, 3 `snapshots/`,
`outcomes/accepted.json`. Для releases.search есть и DTO финального результата,
и accepted-конверт, и succeeded-операция с тем же результатом.

## Уточнения спеки 15

- Конверт команды и три взаимоисключающих формы ответа, статус и результат операции.
- Структуры снимка, дорожек/статистики и payload каждого события.
- Обязательный nullable activeId/playback; контекст episode и раздельные ID источников.
- Единицы времени, Long/JSON number и безопасный диапазон JS, совместимость новых полей.
- Форма схемы/значений настроек, write-only секреты; операнды playback.command.
- Поля confirmed/expectedProfileRevision вынесены из примеров args профилей в конверт.
- Отмена, владение, проверки backend до побочных эффектов; новые решения Q1–Q7 не приняты.

## Что не проверено и риски

Эмулятор не нужен по A15-1; UI не менялся. Физический Google TV, 4K HDR, HDR/DV/AFR,
декодирование и нагрузка → A02, не проверено. Live-сервисы, HTTP/WS, pairing,
Keystore, бизнес-валидация, deduplication, проверка confirmation/revision/session,
частота событий и lifecycle — задачи последующих реализаций, здесь только контракт.
Сверка TypeScript с фикстурами и веб-сборка — A54, не запускались.
Наличие безопасных DTO не заменяет санитизацию произвольных строк/карт настроек
backend: адреса с user info и секретные ключи должны отбрасываться при проекции.
Вопросы Q1–Q7 сохранены; поиск с ТВ не добавлен. Новых блокирующих вопросов нет.

## Изменённые файлы

- `AGENTS.md`, `README.md`, `docs/04-architecture.md`: одна запись нового модуля.
- `settings.gradle.kts`: include `:remote:server`.
- `docs/15-phone-remote.md`: точечные уточнения раздела «Протокол» и его подраздела профилей.
- `remote/server/build.gradle.kts`, этот отчёт.
- `remote/server/src/main/kotlin/app/plasmatv/remote/protocol/`: `Models.kt`,
  `ProtocolRegistry.kt`, `ProtocolCodec.kt`, `OperationResultSerializer.kt`, `RemoteBackend.kt`.
- `remote/server/src/test/kotlin/app/plasmatv/remote/protocol/FixturesTest.kt`.
- `remote-web/src/protocol/v1.ts`, `remote-web/fixtures/v1/README.md`, 100 JSON-файлов
  перечисленных выше групп. Чужие untracked `node_modules/`, `package.json`,
  `pnpm-lock.yaml` в корне не менялись и в коммит не включены.

Хеш финального коммита передан в worker_done (самоссылка в содержимом коммита не нужна).

## Правки по ревью, 2026-11-30

Основание: [RV-A50](../../agents/reviews/W5-a50.md) и решения оркестратора по R5, R6.
Начал предыдущий исполнитель (прерван лимитом Codex), закончил Claude Sonnet 5.5.

| № | Что сделано |
| --- | --- |
| R1 | `StrictJson.kt`: строки вместо boolean/чисел в конверте и `args` → `BAD_REQUEST`; `null` в `settings.values` допускается |
| R2 | `values` — `JsonElement`; типы `list`, `address`, `json`; подписи RU/EN; `sections`; причина, версия и задержка в `settings.test`; `remoteWritable` |
| R3 | `catalog.genres` (команд стало 29), `CatalogSort`, типизированные необязательные `filters` |
| R4 | Необязательные поля экранов; `tvName` и `preparationOperation` в снимке |
| R5 | `id` nullable только у ошибки; пять фикстур `errors/no-id.*` |
| R6 | `BackendEvent`, `BackendSnapshot`, `SessionRevokedMessage`, `RemoteBackend.operation`; курсор и дедупликация — у транспорта A51; обновлены A15-2 п. 4–5 |
| R7 | `FieldCoverageTest`: каждое поле DTO есть в фикстурах; `result` только у `succeeded`, `error` только у `failed` |
| R8–R11 | Редактирование `toString`; совместимость enum в спеке; `SerializationException`; enum `target`, `language`, нижний регистр UUID, дата спеки, перенос отчёта |

Не делалось: `protocolVersion` в снимке (R9, «по решению»).

| Команда | Начало (+05:00) | Exit | Время, с | Итог |
| --- | --- | --- | --- | --- |
| `./gradlew :remote:server:test test :app-tv:assembleDebug --offline` | 2026-11-30T04:57:37 | 1 | 5 | `Gradle build daemon has been stopped: stop command received` |
| то же, повтор | 2026-11-30T04:57:47 | 1 | 4 | то же |
| то же, свой реестр демонов | 2026-11-30T04:58:04 | 1 | 9 | 12 тестов, 1 падение: `FieldCoverageTest` после чистки фикстур |
| то же, после правки теста | 2026-11-30T04:58:27 | 0 | 1 | BUILD SUCCESSFUL; 2 задачи выполнены, 119 up-to-date |
| `./gradlew :remote:server:test --rerun-tasks --offline` | 2026-11-30T04:58:36 | 0 | 2 | 12 тестов, 0 падений |

«Свой реестр демонов» — `-Dorg.gradle.daemon.registry.base=<временный каталог>`.
TypeScript 5.9.2 (временная установка вне проекта), `tsc --strict --noEmit`: 107 фикстур
соответствуют типам `v1.ts`, exit 0. Скрипт сверки Kotlin ↔ TS: 258 полей, enum и реестр
команд без расхождений; `OperationResult` не сверялся (в TS это не `interface`).

Не проверено: эмулятор (по A15-1 не нужен), lint, HTTP/WS, живые сервисы; TV → A02, не проверено.
