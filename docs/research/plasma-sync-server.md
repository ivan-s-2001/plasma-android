# Сервер Plasma Sync: проект и сравнение стека

> **Цель:** подготовить проект self-hosted сервера Plasma Sync и провайдера на ТВ (A33), чтобы владелец выбрал стек, а реализация шла по готовой спецификации.
> **Статус:** действует: решения приняты владельцем 2026-12-01
> **Обновлено:** 2026-12-01 · **Решения:** 2026-11-21, 2026-11-23, 2026-11-30, 2026-12-01
> **Связанные:** [продуктовые правила](../14-sync.md), [контракт данных](../22-sync-contract.md), [runtime](../24-sync-runtime.md), [API провайдеров](../28-sync-provider-api.md), [решения](../11-decisions.md), [пульт телефона](../15-phone-remote.md), [дизайн-система 8.12](../design/18-design-system.md#812-синхронизация)

Проект сервера; решения владельца 2026-12-01 внесены — стек, транспорт и вход: [запись](../11-decisions.md#2026-12-01-владелец-сервер-plasma-sync--стек-транспорт-и-вход). Код не писался; в репозитории [plasma-media/plasma-sync](https://github.com/plasma-media/plasma-sync) ничего не создавалось. Опорные решения владельца: синхронизация без шифрования, кодов восстановления и связывания ТВ (2026-11-23); несколько провайдеров одновременно, LAN-синхронизации нет (2026-11-21); Plasma Sync в R1, сервер пишем сами в отдельном репозитории и запускаем Docker-контейнером (2026-11-30, [состав R1](../11-decisions.md#2026-11-30-владелец-состав-r1)).

## 1. Что сервер должен уметь и чего не делает

Требования выведены из порта [SyncDestination.kt](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncDestination.kt), двух образцов (DriveDataset.kt, [CursorProviderTest.kt](../../legacy/providers/sync/cursor-test/src/test/kotlin/app/plasmatv/providers/sync/cursor/CursorProviderTest.kt)) и [требований к self-hosted протоколу](../22-sync-contract.md#требования-к-self-hosted-протоколу-сервер-в-другом-репозитории).

| Операция ядра | Что нужно от сервера |
| --- | --- |
| `inspect()` → `RemoteCut` | Голова набора: group, generation, parent, число блоков снимка, предки, непрозрачная версия (покрывает снимок **и** последующие пакеты), точный дескриптор публикации. Пустой сервер — явный ответ «набора нет», не 404 |
| `block(cut, i)` | Блок снимка по индексу (≤ 256 KiB хранимых байт, ≤ 256 блоков) |
| `readPackets(cut)` | Все пакеты поколения в пределах версии среза, постранично, без смешения поколений |
| `stage(publication)` | Загрузка блоков нового снимка без объявления поколения |
| `commit(expectedVersion, staged)` | Атомарный compare-and-swap головы; повтор с тем же `staged` идемпотентен; «создать, только если пусто» |
| `SyncProvider.exchange()` | Идемпотентная запись пакета (≤ 1 MiB) с ACK после устойчивого commit; чтение новых пакетов по курсору; отказ записи в устаревшее поколение |

**Ключевой вывод для выбора стека.** Серверу не нужно понимать события, снимки и слияние: пакеты и блоки для него — непрозрачные байты. Сервер проверяет только верхний уровень пакета (`format`, `group`, `generation`) и размеры. Слияние, tombstones, неприменённые события, received/applied ACK остаются в `:core:sync` на ТВ. Поэтому переиспользование wire-моделей `:core:sync` на сервере почти ничего не даёт: общими остаются ~10 DTO HTTP API, а их совместимость проверяется фикстурами (см. §2.3).

Сервер **не**: шифрует данные (решение 2026-11-23); сливает события; хранит пароли, OAuth-токены или секреты ТВ (пароль сервера — только в виде медленного хеша, §4); даёт права пульта или управления плеером (права sync и пульта не смешиваются, [14-sync](../14-sync.md#подтверждённая-граница)); служит LAN-синхронизацией между устройствами (LAN-синхронизация исключена, решение 2026-11-21). Обнаружение сервера ТВ — автопоиск через mDNS в домашней сети (решение 2026-12-01, §4.1); адрес вручную — для интернета/обратного прокси.

## 2. Сравнение стека сервера

### 2.1 Таблица

Размер образа и RAM — **оценки по типичным конфигурациям, не замер**. Стек решён владельцем 2026-12-01; замер фактических значений — задача S0 (§8).

| Критерий | Kotlin/Ktor на JVM | Kotlin/Ktor, GraalVM native-image | Go (`net/http` + `modernc.org/sqlite`) | Node/TypeScript (Node 24, `node:sqlite`) | Rust (axum + rusqlite `bundled`) |
| --- | --- | --- | --- | --- | --- |
| Образ (сжатый) | ≈ 70–110 MB: JRE 21 (jlink или distroless `java21` ≈ 192 MB несжатый) + jar | ≈ 30–60 MB | ≈ 8–15 MB: статический бинарник на `distroless/static` (≈ 2 MiB) | ≈ 55–70 MB (`node:24-slim`/alpine + bundle) | ≈ 5–10 MB |
| RAM в простое | ≈ 60–120 MB (с `-Xmx64m`, SerialGC) | ≈ 20–40 MB | ≈ 10–20 MB | ≈ 40–60 MB | ≈ 5–10 MB |
| Старт на Raspberry Pi 4 | 1–3 с | < 0,1 с | < 0,1 с | ≈ 0,3–0,5 с | < 0,1 с |
| Переиспользование кода с ТВ | Тот же язык, kotlinx.serialization, корутины. Общие DTO — через публикацию артефакта (GitHub Packages Maven требует токен даже для публичных пакетов) или копию с фикстурами. Ядро на сервере не нужно (§1) | То же, но reflection-зависимости (logback и др.) требуют настройки | Нет; совместимость — OpenAPI + общие JSON-фикстуры | Нет; есть готовый в проекте toolchain Node 24.15.0/pnpm ([A54](../../AGENTS.md)) и TS-типы по образцу пульта | Нет; фикстуры |
| SQLite | xerial `sqlite-jdbc`: нативные библиотеки в jar, linux aarch64 (glibc) есть | sqlite-jdbc поддерживает native-image с 3.40.1.0; static musl aarch64 ограничен | Чистый Go без cgo; медленнее C-версии, для нагрузки Plasma Sync достаточно | Встроенный `node:sqlite`: release candidate с Node 24.15.0; альтернатива — `better-sqlite3` (нативный addon) | Компиляция C SQLite через `cc`; нужен C-кросс-тулчейн |
| Мультиархитектурный образ (amd64/arm64) | Просто: jar не зависит от архитектуры, buildx только копирует jar на многоархитектурную базу | Сложно: компиляция отдельно под каждую архитектуру на нативных раннерах (`ubuntu-24.04-arm`) | Проще всех: `GOOS/GOARCH`, `CGO_ENABLED=0` в одной стадии, armv7 бесплатно | Просто: JS не зависит от архитектуры; без нативных addon | Средне: `cargo-zigbuild`/`cross` или нативные раннеры |
| Тестируемость | `testApplication` Ktor, JUnit; можно гонять ТВ-провайдер против сервера в одном JVM-тесте при общей сборке | Как JVM + отдельный прогон native-бинарника | `httptest` в stdlib, табличные тесты, race detector | vitest/node:test; без типов на границе — риск | `axum` + `tower` тесты; строгие типы |
| Сопровождение | Один язык с ТВ; JVM-обновления и GC-тюнинг для слабых NAS | + хрупкость native-image метаданных | Стабильная stdlib, минимум зависимостей; типовой стек self-hosted сервисов | Частые обновления зависимостей; Node 24 LTS до 2028 | Высокий порог входа; лучший footprint |
| Healthcheck в distroless | `java -jar … healthcheck` — запуск JVM каждые 30 с дорог; нужен образ с `curl`/`wget` | Подкоманда бинарника | Подкоманда бинарника | `node healthcheck.js` | Подкоманда бинарника |

Источники: [Ktor и GraalVM](https://ktor.io/docs/graalvm.html) (только движок CIO); [modernc.org/sqlite](https://pkg.go.dev/modernc.org/sqlite) (без cgo, linux/arm64, медленнее C); [node:sqlite](https://nodejs.org/download/release/v26.13.0/docs/api/sqlite.html) (статус release candidate с v24.15.0 и v25.7.0); [xerial sqlite-jdbc](https://github.com/xerial/sqlite-jdbc) (native-image с 3.40.1.0, таблица платформ); [rusqlite](https://github.com/rusqlite/rusqlite) (`bundled` собирает C через `cc`); [distroless](https://github.com/GoogleContainerTools/distroless) и [обзор размеров](https://bell-sw.com/blog/distroless-containers-for-security-and-size); [Docker multi-platform builds](https://docs.docker.com/build/building/multi-platform/) (QEMU медленно для компиляции, кросс-компиляция в multi-stage предпочтительна); [arm64-раннеры GitHub](https://github.blog/changelog/2025-08-07-arm64-hosted-runners-for-public-repositories-are-now-generally-available/) (бесплатно для публичных репозиториев) и [в приватных](https://github.blog/changelog/2026-01-29-arm64-standard-runners-are-now-available-in-private-repositories); [GitHub Packages Maven](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) (установка пакетов по токену). Проверено поиском 2026-11-30; версии и размеры уточнить в S0.

### 2.2 Стек: Go (решение владельца 2026-12-01)

**Go** — `net/http` из stdlib, `modernc.org/sqlite`, образ на `distroless/static`, multi-arch одной стадией кросс-компиляции. Причины: сервер работает на Raspberry Pi и NAS, где RAM и размер образа заметны; сервер не разбирает события, поэтому главный довод за Kotlin (переиспользование `:core:sync`) не срабатывает; мультиархитектурная сборка и healthcheck самые простые.

**Запасной вариант (не потребовался) — Kotlin/Ktor на JVM**, если бы владелец ставил единый язык выше footprint: сборка multi-arch тоже простая, но RAM в простое в 4–6 раз выше, а healthcheck требует утилиты в образе. GraalVM native-image не рекомендуется: выигрыш в памяти съедается сборкой по архитектурам и хрупкостью метаданных. Node/TypeScript разумен при желании держать один toolchain с веб-пультом, но `node:sqlite` только недавно получил статус release candidate. Rust даёт лучший footprint, но избыточен для сервиса такого объёма.

### 2.3 Совместимость клиента и сервера без общего кода

Тот же приём, что у пульта телефона ([15-phone-remote](../15-phone-remote.md)): в серверном репозитории лежат `openapi/v1.yaml` и каталог `fixtures/v1/*.json` (запросы, ответы, ошибки). Сервер проверяет фикстуры своими тестами; ТВ-провайдер — JVM-тестом, копия фикстур фиксируется по commit серверного репозитория. Плюс чёрный ящик: набор conformance-тестов сервера (S6) запускается против собранного контейнера в CI сервера, а интеграционный прогон ТВ (T5) — против того же образа.

## 3. API сервера v1

### 3.1 Общие правила

- HTTP/1.1, JSON (UTF-8); пакеты и блоки — тела `application/json` / `application/octet-stream` без перекодирования. Альтернативы (gRPC, WebSocket) не дают выигрыша: обмен редкий (прогресс пачками раз в 15 с, опрос раз в 60 с — [runtime](../24-sync-runtime.md)), а OkHttp и обратные прокси владельца лучше всего работают с обычным HTTP.
- Версия протокола — префикс пути `/v1` и поле `protocols` в `/v1/info`. Клиент шлёт `Plasma-Sync-Protocol: 1`; неподдерживаемая версия → `400 protocol_unsupported` → `UPDATE_REQUIRED`. Новые поля в ответах допустимы в пределах v1, новые обязательные поля запроса — только в v2.
- Авторизация — `Authorization: Bearer <token>` (§4); кроме `/healthz`, `/v1/info`, `/v1/login`.
- Ошибки — `application/problem+json` по [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) с машинным полем `code`; при 429/503 — `Retry-After`.
- Целостность пакета — заголовок `Content-Digest: sha-256=:…:` ([RFC 9530](https://www.rfc-editor.org/rfc/rfc9530)); сервер сверяет перед записью.
- `revision` — монотонный счётчик набора на сервере: увеличивается при каждой записи пакета и смене головы. Номер пакета (`seq`) равен `revision` в момент его записи. Записи сериализуются одним писателем SQLite, поэтому видимый `seq` никогда не «появляется позже» меньшим номером — курсор `after=seq` надёжен; дыры (пакеты собственного устройства, старые поколения) допустимы, клиент учитывает конкретные ID ([контракт](../22-sync-contract.md#доставка-ack-и-ошибки)).
- ACK (2xx на запись) — только после commit транзакции SQLite в режиме WAL с `synchronous=FULL`.
- Каждый ответ о наборе содержит `serverId`; провайдер сверяет его с `destinationId` и при расхождении (другой сервер за тем же адресом, ошибка прокси) возвращает `AUTHORIZATION`, не считая набор пустым ([28-sync-provider-api](../28-sync-provider-api.md#что-происходит-на-телевизорах): пустой ответ при потере прав не основание для перезаписи).

### 3.2 Эндпоинты

| Метод и путь | Доступ | Назначение | Вызов на ТВ |
| --- | --- | --- | --- |
| `GET /healthz` | без auth | `200 ok` при доступной БД; без сведений о наборе | Docker healthcheck |
| `GET /v1/info` | без auth | `{server:"plasma-sync", version:"1.0.0", protocols:[1], serverId, limits}` | «Проверить» в настройках |
| `POST /v1/login` | без auth, лимит попыток | `{password, deviceName}` → `{deviceId, token, serverId}`; токен устройства показывается один раз | «Подключить»: пароль сервера (§4) |
| `GET /v1/devices` | токен | `[{id, name, createdAt, lastSeenAt, current}]` | список устройств, «N устройств» |
| `DELETE /v1/devices/{id}` | токен | отзыв устройства (в том числе своего: «Забыть сервер») | детали провайдера |
| `GET /v1/dataset` | токен | `{serverId, revision, head:null}` или `{serverId, revision, head:{group, generation, parent, ancestors[], staging, blockCount}}` | `inspect()` |
| `GET /v1/dataset/changes?since=<revision>&timeout=25` | токен | long-poll: `200 {revision}` при изменении, `204` по таймауту | `wake()` в foreground |
| `GET /v1/stagings/{staging}/blocks/{i}` | токен | байты блока | `block()` |
| `GET /v1/generations/{g}/packets?after=<seq>&upTo=<revision>&excludeOwn=true` | токен | страница ≤ 64 пакетов и ≤ 4 MiB (минимум один): `{items:[{seq, id, packet:<исходный JSON>}], next:<seq>|null}` | `readPackets()`, `exchange()` |
| `PUT /v1/generations/{g}/packets/{id}` | токен | идемпотентная запись; `201 {seq}` или `200 {seq}` при повторе тех же байт | `exchange()` |
| `POST /v1/stagings` | токен | `{group, generation, parent}` → `{staging}` | `stage()` |
| `PUT /v1/stagings/{staging}/blocks/{i}` | токен | блок снимка; повтор тех же байт идемпотентен | `stage()` → `writeBlocks` |
| `POST /v1/dataset/head` | токен | `{staging, blockCount, expectedRevision}` → новая голова | `commit()` |
| `DELETE /v1/dataset?confirm=<serverId>` | токен | удаление серверной копии — отдельная операция; UI — после ответа на [14 Q1](../14-sync.md#открытые-вопросы) | не в R1 UI, только API |

**Пакет.** `id` — шестнадцатеричный SHA-256 тела: повтор после потерянного ответа даёт тот же `id`, и `PUT` идемпотентен без хранения ID на ТВ. Те же `id` с другими байтами → `409 object_conflict`. Сервер проверяет: тело ≤ 1 MiB (`MAX_PACKET_BYTES`), JSON-объект, `format == 1`, `group` равен группе головы, `generation` равен `{g}` и голове. Запись в не-головное поколение → `409 bootstrap_required` с текущей головой. Пакеты, повторно упакованные после рестарта, получают новый `id`; дубликаты event ID ядро применяет идемпотентно ([28](../28-sync-provider-api.md#повседневный-обмен)).

**Снимок и голова.** Блоки непрозрачны (кодек [SnapshotTransfer.kt](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SnapshotTransfer.kt) с SHA-256 целого снимка). `POST /v1/dataset/head` в одной транзакции:

1. Голова уже указывает на этот `staging` → `200` (повтор commit, `RouteConnection.finish` после рестарта).
2. `generation` из staging уже есть в цепочке с другим staging → `409 generation_conflict`.
3. `expectedRevision ≠ revision` → `412 revision_mismatch` → `STALE_CHOICE` (как сравнение версии у Drive: новые пакеты после просмотра требуют нового сравнения).
4. Есть голова и `parent ≠ head.generation`, или головы нет и `parent ≠ null` → `409 generation_conflict`. Так сервер даёт атомарное «создать, только если пусто», которого нет у Drive: две одновременные первые публикации не образуют развилку, проигравший получает конфликт.
5. Не все блоки `0..blockCount-1` загружены → `400 staging_incomplete`; staging старше 7 дней удалён → `404 staging_expired` → `STALE_CHOICE`.
6. Иначе: голова := staging, `ancestors` дополняется прежней головой, `revision++`.

Дополнительное пустое назначение (сценарий «к Drive добавили свой сервер») публикует снимок текущего поколения с `parent = null` — шаг 4 это допускает только для пустого сервера ([28](../28-sync-provider-api.md#drive-v2-как-заполнить-второе-хранилище)).

**Дескриптор публикации.** Провайдер строит `RemoteCut.publication` и результат `stage()` одной функцией как канонический JSON `{"staging":"…","blocks":N}`; `RemoteCut.version` — десятичная `revision`. Тогда `cut.publication == staged` после commit, как требует `RouteConnection`.

### 3.3 Ошибки и сопоставление с `SyncError`

| HTTP / `code` | `SyncError` | Поведение runtime ([24](../24-sync-runtime.md#сообщения-и-повторы)) |
| --- | --- | --- |
| нет соединения, DNS, TLS-ошибка, 502/503 | OFFLINE | backoff |
| 408, 504, таймаут клиента | TIMEOUT | backoff |
| 429 `rate_limited`, 507 `storage_full` | QUOTA | backoff, `Retry-After` учитывается |
| 401 `unauthorized` / `revoked`, `serverId` не совпал | AUTHORIZATION | PAUSED, «Подключите заново» |
| 400 `protocol_unsupported` | UPDATE_REQUIRED | PAUSED |
| 409 `bootstrap_required`, 410 для старого поколения | BOOTSTRAP_REQUIRED | сверка через `reconcile` в следующем проходе |
| 409 `generation_conflict` | GENERATION_CONFLICT | PAUSED, выбор набора |
| 412 `revision_mismatch`, 404 `staging_expired` | STALE_CHOICE | новое сравнение |
| 400 `invalid`, digest не совпал, 409 `object_conflict`, 413 `too_large` | INVALID_DATA | PAUSED |
| 500 | OFFLINE | backoff (сбой сервера временный; переполнение диска — 507) |

### 3.4 Лимиты по умолчанию

Пакет 1 MiB, хранимый блок 256 KiB, 256 блоков на снимок (совпадает с `MAX_*` в ядре); страница 64 пакета / 4 MiB; общий объём БД `PLASMA_SYNC_MAX_STORAGE` = 1 GiB; на токен — 10 запросов/с и 4 одновременных соединения, один long-poll; тело `POST`-запросов с JSON ≤ 16 KiB. Значения отдаются в `/v1/info.limits`; клиент не шлёт больше. Числовой предел журнала и пороги compaction — открытые [22 Q2](../22-sync-contract.md#открытые-вопросы) / [14 Q3](../14-sync.md#открытые-вопросы); сервер их не решает, а ограничивает только объём.

### 3.5 Обмен на ТВ (`exchange`)

1. `GET /v1/dataset` → `RemoteCut`; `head == null` → `BOOTSTRAP_REQUIRED`.
2. `port.reconcile(cut)`.
3. Курсор `(generation, seq)` другого поколения → `seq = 0`.
4. Страницы `GET …/packets?after=seq&upTo=revision&excludeOwn=true`: каждый пакет → `port.receive`; после страницы курсор сохраняется (DEVICE, не секрет). Повтор после сбоя безопасен.
5. `port.nextBatch(cut.generation)` → `PUT` → `port.confirmStored` только после 2xx.
6. `morePending` = был исходящий пакет или `next != null`.

Long-poll `GET /v1/dataset/changes` держится одним запросом, пока приложение на экране, и вызывает `wake()`; в фоне не используется. Он даёт «в реальном времени» из макета и не обязателен для корректности: опрос раз в 60 с остаётся.

## 4. Аутентификация и подключение ТВ

> Решено владельцем 2026-12-01: [запись в решениях](../11-decisions.md#2026-12-01-владелец-сервер-plasma-sync--стек-транспорт-и-вход). Рекомендованный ранее вариант A (коды подключения) отменён → [Отменено](../11-decisions.md#отменено); этот раздел приведён к решению.

### 4.1 Пароль сервера и токен устройства (решение 2026-12-01)

- Вход ТВ — по паролю сервера: переменная `PLASMA_SYNC_PASSWORD` в `compose.yaml`, или пароль задаётся при первом входе.
- Сервер в домашней сети находится автоматически через mDNS; адрес вводится вручную для доступа через интернет или обратный прокси.
- На каждом ТВ вход одинаковый: выбрать сервер и ввести пароль (можно с телефона через пульт, [15](../15-phone-remote.md): с телефона заполняются секреты).
- После успешного входа ТВ получает собственный токен устройства; пароль на ТВ не хранится.
- Список устройств доступен на любом подключённом ТВ: любое устройство отключается из списка на любом ТВ.
- Сервер хранит только хеш пароля — медленный хеш, например argon2id/bcrypt; число попыток входа ограничено.
- Коды подключения и подтверждение на первом ТВ не используются.

### 4.2 Поток входа (по решению 2026-12-01)

1. Пароль сервера задаётся переменной `PLASMA_SYNC_PASSWORD` в `compose.yaml`; если переменная не задана, пароль устанавливается при первом входе.
2. ТВ: сервер выбирается из результатов mDNS-автопоиска в домашней сети; адрес вводится вручную для доступа через интернет или обратный прокси.
3. Ввод пароля — на ТВ или с телефона через пульт ([15](../15-phone-remote.md): с телефона заполняются секреты).
4. Успешный вход → сервер выдаёт токен устройства: 32 случайных байта, base64url с префиксом `pss_`; сервер хранит только SHA-256 токена. Пароль на ТВ не хранится.
5. Сервер хранит пароль только в виде медленного хеша (argon2id/bcrypt); попытки входа ограничены лимитом.
6. Отзыв: список устройств на любом ТВ (`DELETE /v1/devices/{id}`); отозванный токен сразу получает `401 revoked`, открытый long-poll закрывается.
7. Серверный `deviceId` — идентификатор доступа, не `deviceId` ядра синхронизации; их не смешивают (правило ID в [AGENTS.md](../../AGENTS.md)).

Токены, пароль сервера и тела пакетов в логи не пишутся. Права Plasma Sync не дают доступа к пульту и плееру.

### 4.3 HTTPS и HTTP

- Сервер слушает HTTP на `8080` внутри контейнера; TLS — обратный прокси владельца (Caddy, Traefik, nginx) с настоящим сертификатом. Встроенного TLS и самоподписанных сертификатов в R1 нет; глобальное отключение проверки TLS запрещено ([14](../14-sync.md#подключение-защита-выход-и-восстановление)).
- Решение владельца 2026-12-01: `https://` — для любых адресов; `http://` — только если хост разрешается в частный адрес (RFC 1918, link-local, `fc00::/7`), с предупреждением в настройках «Без шифрования — только для домашней сети». Так уже работают TorrServer и пульт телефона. Риск: пароль и токен видны в домашней сети при перехвате трафика. Требование контракта уточнено ([22](../22-sync-contract.md#требования-к-self-hosted-протоколу-сервер-в-другом-репозитории)).
- `PLASMA_SYNC_TRUST_PROXY=true` разрешает брать IP клиента из `X-Forwarded-For` (нужен только для лимитов попыток входа).

## 5. Хранение

**SQLite**, один файл `/data/plasma-sync.db`, WAL, `synchronous=FULL`, `foreign_keys=ON`, `busy_timeout`; один писатель (`BEGIN IMMEDIATE`). Блобы до 1 MiB хранятся в БД: один файл проще резервировать, чем каталог объектов.

```sql
meta(key TEXT PRIMARY KEY, value TEXT NOT NULL);                 -- server_id, revision, head, password_hash (argon2id/bcrypt)
devices(id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash BLOB NOT NULL UNIQUE,
        created_at INTEGER NOT NULL, last_seen_at INTEGER, revoked_at INTEGER);
stagings(id TEXT PRIMARY KEY, group_id TEXT NOT NULL, generation TEXT NOT NULL, parent TEXT,
         created_by TEXT NOT NULL, created_at INTEGER NOT NULL);
blocks(staging TEXT NOT NULL REFERENCES stagings(id) ON DELETE CASCADE, idx INTEGER NOT NULL,
       body BLOB NOT NULL, PRIMARY KEY (staging, idx));
generations(id TEXT PRIMARY KEY, group_id TEXT NOT NULL, parent TEXT, staging TEXT NOT NULL UNIQUE,
            block_count INTEGER NOT NULL, committed_at INTEGER NOT NULL, revision INTEGER NOT NULL);
packets(seq INTEGER PRIMARY KEY, generation TEXT NOT NULL, object_id TEXT NOT NULL, device TEXT NOT NULL,
        body BLOB NOT NULL, created_at INTEGER NOT NULL, UNIQUE (generation, object_id));
```

- **Миграции:** пронумерованные SQL-файлы внутри бинарника, версия в `PRAGMA user_version`, только вперёд. Перед миграцией — `VACUUM INTO '/data/backups/pre-v<N>.db'`. Файл новее поддерживаемой версии → отказ старта с понятным сообщением (откат образа не портит БД).
- **Резервная копия:** `docker exec plasma-sync plasma-sync backup /data/backups/<дата>.db` (`VACUUM INTO`, согласованная копия без остановки). Копировать живой файл с `-wal` нельзя. Восстановление: остановить контейнер, заменить файл. После восстановления старой копии `revision` уменьшается — ТВ видят иную голову и проходят обычную сверку поколений; явной защиты от отката в R1 нет.
- **Очистка:** незакоммиченные staging — через 7 дней. Пакеты и блоки старых поколений — предложение: хранить голову и одно предыдущее поколение, остальные удалять после устойчивого commit новой головы (barrier контракта). Окончательная политика — открытый [22 Q3](../22-sync-contract.md#открытые-вопросы).
- **Лимит размера:** `PLASMA_SYNC_MAX_STORAGE`; при превышении запись → `507 storage_full` (QUOTA), чтение работает.
- **Пароль:** хранится только в виде медленного хеша (argon2id/bcrypt) в `meta` (`password_hash`); задаётся переменной `PLASMA_SYNC_PASSWORD` в `compose.yaml` или при первом входе (§4.2). Отдельной таблицы кодов нет (§3.2).
- **Группы и пользователи:** решено 2026-12-01 — один набор (одна группа) на сервер; схема не содержит `dataset_id`, а вторая семья запускает второй контейнер. Добавить `dataset_id` позже — миграция без смены API для существующих устройств ([решение](../11-decisions.md#2026-12-01-владелец-сервер-plasma-sync--стек-транспорт-и-вход)).

## 6. Docker

### 6.1 Образ и запуск

- Образ `ghcr.io/plasma-media/plasma-sync`, теги `1.0.0`, `1.0`, `1`, `latest`; манифест amd64 + arm64 (armv7 — бесплатно для Go/Rust, для JVM-варианта не обещается). Пользователь без root (uid 10001), только `/data` на запись, порт 8080.
- Публикация на GHCR из GitHub Actions по git-тегу: `docker/build-push-action` с `--provenance` и SBOM; для Go — кросс-компиляция в multi-stage без QEMU. Лицензия репозитория и образа — GPL-3.0 (решение 2026-12-01): публикация лицензией не блокирована; push и публикация — только по поручению владельца.
- `HEALTHCHECK CMD ["/plasma-sync","healthcheck"]` — подкоманда бинарника запрашивает `/healthz` (в distroless нет `curl`).

| Переменная | По умолчанию | Смысл |
| --- | --- | --- |
| `PLASMA_SYNC_DATA` | `/data` | каталог БД и резервных копий |
| `PLASMA_SYNC_PORT` | `8080` | порт HTTP |
| `PLASMA_SYNC_PUBLIC_URL` | — | адрес для сообщения в логах при старте |
| `PLASMA_SYNC_PASSWORD` | — | пароль сервера; не задан → задаётся при первом входе (§4.2) |
| `PLASMA_SYNC_MAX_STORAGE` | `1GiB` | предел объёма БД |
| `PLASMA_SYNC_TRUST_PROXY` | `false` | доверять `X-Forwarded-For` |
| `PLASMA_SYNC_LOG_LEVEL` | `info` | уровень логов |

```yaml
services:
  plasma-sync:
    image: ghcr.io/plasma-media/plasma-sync:1
    restart: unless-stopped
    ports:
      - "8443:8080"          # в LAN; за обратным прокси порт можно не публиковать
    volumes:
      - plasma-sync-data:/data
    environment:
      PLASMA_SYNC_PUBLIC_URL: "https://sync.example.lan"
volumes:
  plasma-sync-data:
```

Первый запуск: `docker compose up -d`, затем `docker compose logs plasma-sync` — адрес и serverId; пароль задаётся `PLASMA_SYNC_PASSWORD` или при первом входе (§4.2).

## 7. Провайдер на ТВ (A33)

### 7.1 Модуль

`providers/sync/plasma-sync` (Gradle `:providers:sync:plasma-sync`, пакет `app.plasmatv.providers.sync.plasmasync`), зависимости `:core:sync`, `:core:network` — по образцу google-drive ([28](../28-sync-provider-api.md#подключение-модуля)).

| Класс | Ответственность |
| --- | --- |
| `PlasmaSyncClient` | HTTP API v1 на OkHttp, заголовки протокола и digest, `problem+json` → `SyncFailure`, отмена корутины прерывает вызов |
| `PlasmaSyncDataset : SyncDestination` | `inspect/block/readPackets/stage/commit` по §3, `connect` → `SyncProvider` с алгоритмом §3.5, проверка `serverId` |
| `PlasmaSyncProvider` | проверка адреса и `/v1/info`, mDNS-автопоиск сервера, `login`, список/отзыв устройств, `destination(serverId)` |
| `PlasmaSyncTokenVault` | токен в `PrivateCredentialFile` (Keystore), как `GoogleTokenVault` |
| `PacketCursorStore` | курсор `(serverId, generation, seq)`; потеря курсора безопасна |

В приложении: фабрика `"plasma-sync"` в `AppContainer.syncConnections`, `routeId = "plasma-sync"` (один сервер на ТВ в R1), `destinationId = serverId` (несекретный, переживает смену адреса LAN ↔ прокси); `PlasmaSyncController` по образцу `GoogleSyncController`: восстановление при старте, `connect()`/выбор набора, пауза, отзыв. Тип доставки — `STORAGE`.

### 7.2 Данные SHARED / DEVICE

| Ключ | Область | Примечание |
| --- | --- | --- |
| `sync.plasma.url` | SHARED | без user info, query и fragment, как `torrserver.url`; второй ТВ выбирает сервер (mDNS-автопоиск или адрес) и вводит пароль. Новый ключ реестра: правка [22 → реестр](../22-sync-contract.md#реестр-данных-v1) и `SharedSchema.settings` в задаче T2 |
| токен устройства | DEVICE secret | Keystore, `sync-plasma-grant.enc`, вне backup |
| `serverId`, серверный `deviceId` | DEVICE | в связи маршрута (`ProviderLinkStore`) и файле токена |
| имя устройства | DEVICE | по умолчанию модель ТВ, редактируется |
| курсор пакетов | DEVICE | не секрет |

### 7.3 Ошибки, офлайн, UI

- Ошибки — таблица §3.3; статус маршрута не содержит URL, токенов и тел ([24](../24-sync-runtime.md#сообщения-и-повторы)).
- Сервер недоступен (ТВ вне дома, сервер выключен) — `OFFLINE`, данные пишутся локально, другие провайдеры работают; при наличии только LAN-адреса это обычное состояние, не авария.
- UI по [DS 8.12](../design/18-design-system.md#812-синхронизация) и макету [settings-sync-server.html](../design/design/screens/settings-sync-server.html): список найденных серверов (mDNS-автопоиск) или «Адрес сервера» вручную, «Пароль сервера» (ввод можно с телефона через пульт, [15](../15-phone-remote.md): с телефона заполняются секреты), «Имя этого устройства», блок проверки «Сервер отвечает · Plasma Sync 1.0», кнопки «Подключить» / «Проверить». Число устройств известно только после подключения (`/v1/devices`), до него `/v1/info` его не раскрывает. Детали подключённого провайдера: список устройств с «Отключить» — работает на любом ТВ. Карточка Plasma Sync в онбординге [DS 8.13](../design/18-design-system.md#813-первый-запуск) открывает ту же панель.

## 8. План задач

Классы исполнителей — как в [дорожной карте](../10-roadmap.md): `codex` — по готовой спецификации, `claude-judgment` — протокол и безопасность, `claude` — проверки и интеграция. Статусы ведёт только дорожная карта.

**Сервер (репозиторий plasma-sync):**

| ID | Задача | Зависит | Класс | Приёмка |
| --- | --- | --- | --- | --- |
| S0 | Замер прототипов «hello + SQLite» на выбранных стеках: образ, RAM в простое, multi-arch | — | codex | таблица §2.1 заменена замером amd64/arm64 фактических значений |
| S1 | Каркас: конфигурация из env, логи без секретов, `/healthz`, `/v1/info`, CI тестов, лицензия | — | codex | тесты зелёные; секреты не логируются (тест); LICENSE GPL-3.0 в репозитории |
| S2 | Хранилище: схема §5, миграции, `backup`, очистка staging | S1 | codex | миграция с резервной копией; `kill -9` во время записи не теряет подтверждённый пакет |
| S3 | API данных §3: голова CAS, staging/блоки, пакеты, ревизии, лимиты, ошибки, long-poll | S2 | claude-judgment | conformance S6: идемпотентный PUT, конкурентные публикации, «создать, только если пусто», старое поколение |
| S4 | Auth §4: вход по паролю и mDNS-автопоиск, токены устройств, список/отзыв, лимиты попыток | S2 | claude-judgment | перебор пароля ограничен; отзыв закрывает long-poll; в БД только хеш пароля и хеши токенов |
| S5 | Docker и выпуск: multi-arch образ, healthcheck, compose, GHCR по тегу, README self-host | S1 | codex | образ запускается на amd64 и arm64 (arm64 — раннер GitHub, не Raspberry Pi) |
| S6 | OpenAPI v1, фикстуры, conformance-тесты против контейнера | S3, S4 | claude | прогон в CI сервера |

**ТВ (этот репозиторий):**

| ID | Задача | Зависит | Класс | Приёмка |
| --- | --- | --- | --- | --- |
| T1 | Модуль `:providers:sync:plasma-sync` §7.1 | фикстуры S6 (до них — черновик OpenAPI) | claude-judgment | JVM-тесты на MockWebServer: потеря ACK и рестарт, обрыв страницы до сохранения курсора, конкурирующие публикации, `revoked`, чужой `serverId`, второй маршрут рядом с Drive |
| T2 | Документы: реестр `sync.plasma.url`, требования self-hosted, 14 Q7, 28 | — | codex | ссылки проверены `check-links.py` |
| T3 | Подключение в приложении: фабрика, контроллер, восстановление | T1 | codex | `./gradlew test`, сборка |
| T4 | UI 8.12/8.13, правка макета `settings-sync-server.html` | T3 | codex | эмулятор `tv34`: скриншот против макета ±4 dp, фокус на каждом шаге, самое длинное русское имя устройства |
| T5 | Сквозная проверка: два эмулятора + контейнер сервера на хосте (`10.0.2.2`) | T3, S5 | claude | обмен при выключенном отправителе, отзыв, офлайн и возврат; аппаратно → A02, не проверено |

Параллельно идут S0→S1→S2→{S3, S4}→S6 и T1 по черновику API; T3–T5 — после T1 и S5.

## Открытые вопросы

Вопросы владельцу закрыты решением 2026-12-01 ([11-decisions](../11-decisions.md#2026-12-01-владелец-сервер-plasma-sync--стек-транспорт-и-вход)):

Q1: Закрыто 2026-12-01: стек — Go, `net/http` + `modernc.org/sqlite` (§2.2); запасной вариант Kotlin/Ktor на JVM не потребовался.

Q2: Закрыто 2026-12-01: `https://` — для любых адресов; `http://` — только для адресов частной сети (RFC 1918, link-local, `fc00::/7`) с предупреждением «Без шифрования — только для домашней сети» (§4.3). Требование контракта уточнено ([22](../22-sync-contract.md#требования-к-self-hosted-протоколу-сервер-в-другом-репозитории)).

Q3: Закрыто 2026-12-01 иначе, чем предлагалось: коды подключения не используются — вариант A отменён → [Отменено](../11-decisions.md#отменено). Вход по паролю сервера с автопоиском через mDNS; адрес вручную — для доступа через интернет/обратный прокси (§4.1).

Q4: Закрыто 2026-12-01: один набор данных (одна группа) на сервер (§5); вторая семья — второй контейнер.

Q5: Закрыто 2026-12-01: лицензия репозитория plasma-sync и образа GHCR — GPL-3.0.

Открытых вопросов нет.
