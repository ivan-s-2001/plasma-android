# A54 — исправления ревью, 2026-11-30

> Последующие исправления N1–N5 и проверка простоя/возврата вкладки —
> [повторное ревью](REPORT-A54-rereview.md); прежний 30-секундный reconnect заменён.

Основание: [W5-a54](../docs/agents/reviews/W5-a54.md) и прямой dispatch
`task_133865a491b3` / `ctx_91a2e78c06fc`. Выполнены merge main (`3455abf`) и
merge `contributor/w5-a50` (`a411aaa`, включает `d4bdb42`).

Исправлены R1, R2, R4, R5, R6 и принятое решение R7:

- Каждый HTTP-запрос имеет собственный AbortController и таймаут 10 с, включая
  чтение JSON тела. Таймаут освобождает refresh и переводит связь в offline;
  команда повторяется один раз с теми же UUID/телом. Dispose отменяет активные
  запросы. Открытие WS ограничено 10 с; 30 с без событий приводят к проверке
  снимка и переподключению. `online` / возврат видимой вкладки обновляют соединение;
  lifecycle listeners и все обработчики старого сокета освобождаются.
- Продолжения start/reconnect проверяют владельца AbortController; два start
  одновременно создают один сокет. Cursorless `session.revoked` обрабатывается
  до очереди/epoch/sequence, включая отзыв при незавершённом снимке.
- Не-2xx JSON ошибки доступны как `{ id: string | null, error: RemoteError }`
  из command; у operation типизированный `Promise<Operation>`, ошибки HTTP
  выбрасываются как экспортируемый `RemoteRequestError` с status/id/error.
  `retryAfterMs` и PIN/confirmation коды сохраняются. На 401 — сопряжение;
  на CSRF — снимок с новым токеном и один повтор, повторный CSRF → сопряжение.
- R3 согласован main: CSRF восстанавливается из заголовка `X-CSRF-Token`
  GET `/api/state`, WS subprotocol `csrf.<token>`. Токен остаётся в памяти.
- APK использует **node-gradle plugin 7.1.0, download=true**, Node **24.15.0**,
  pnpm **12.5.1**. Системный Node не используется; daemon не останавливался.
  Ivy-репозиторий только `org.nodejs:node` объявлен в settings, соблюдая
  `FAIL_ON_PROJECT_REPOS`. Install явно включает devDependencies; build явно
  production, наследуемый NODE_ENV переопределён. Ошибки инструментов больше
  не подменяются сообщением о версиях. После прогрева работает Gradle offline.
- CLI build также задаёт NODE_ENV=production до запуска Vite; `.env*` отключены
  через `envDir: false`, resolution использует browser/production.
  modulepreload polyfill отключён (R12): отдельный notice Vite в bundle не нужен.
- A50 TS-типы взяты из merge без форка контракта: 29 команд, LocalizedText,
  JsonElement, nullable id. Валидатор проверяет новые фикстуры и управляющий
  отзыв без курсора. Mock отделяет BackendSnapshot от транспортного курсора,
  отдаёт CSRF-ошибку с nullable id; доменные сообщения имеют DomainEventType.

Мелкие правки: R8 — сначала новое состояние, потом инвалидация событий;
R10 — имя TV из снимка и заливка выбранной иконки; R14 — запрет localStorage
не ломает запуск, «Назад» с прямой вложенной ссылки ведёт в корень вкладки;
offline перестал быть входом buildRemoteWeb (это аргумент install).

## Проверки

Хост Linux; **2026-11-30**, JVM JDK 21 / Gradle 9.9.1 / AGP 9.5.1;
Node 24.15.0 / pnpm 12.5.1 / Solid 1.9.16 / Vite 8.4.0 / TypeScript 7.0.2 /
Vitest 5.1.2. Загруженный бинарник
`app-tv/.gradle/nodejs/node-v24.15.0-linux-x64/bin/node --version` → `v24.15.0`, exit 0.

| Команда | Вывод / результат | Exit | Время |
| --- | --- | --- | --- |
| `pnpm --dir remote-web test` | 6 файлов, **133 passed** | 0 | 10.56 с |
| `NODE_ENV=development pnpm --dir remote-web build` | production bundle | 0 | 0.42 с |
| `NODE_ENV=production pnpm --dir remote-web build` | тот же manifest SHA-256 | 0 | 0.41 с |
| `NODE_ENV=development ./gradlew test :app-tv:assembleDebug` | BUILD SUCCESSFUL, production assets в APK | 0 | 2.55 с |
| `./gradlew test` | BUILD SUCCESSFUL, задач Node/pnpm нет | 0 | 2.13 с |
| `./gradlew test --dry-run` | BUILD SUCCESSFUL, нет nodeSetup/pnpmSetup/installRemoteWeb/buildRemoteWeb | 0 | 0.44 с |
| `./gradlew :app-tv:assembleDebug --offline` | BUILD SUCCESSFUL | 0 | 2.24 с |

Перед финальным прогоном полный `test :app-tv:assembleDebug` с nodeSetup/pnpmSetup
также завершился успешно за 1 мин 30 с: 125 tasks, 98 executed.
Новые unit-сценарии: зависшие headers/body, повтор команды после таймаута,
сохранение HTTP-ошибки, CSRF recovery, отзыв при полном буфере, overlapping start,
таймаут открытия/полуоткрытого WS, порядок инвалидации, online/visibility/dispose.

SHA-256 UTF-8 манифеста отсортированных `<sha256>  <relative path>\n`:

```text
810c7c6581c4448c8c0deb51c42a085070754fc02993dc78aa0593dc675296eb
```

Одинаков при обоих NODE_ENV и после сборки Gradle. В APK `assets/remote/index.html`
и ещё 6 ресурсов: **1 267 166 байт**, **526 298 байт** ZIP. Нет mock, fixtures,
тестов, sourcemap, Vite modulepreload polyfill и dev-сборки Solid.
Машинные результаты и воспроизводимый сценарий — [checks/review](checks/review/).

Промежуточные неуспешные прогоны не являются текущими ограничениями:
первый Node plugin добавлял запрещённый project repository; затем provider
outputDir в environment образовал самозависимость задачи — оба исправлены.
Одна сравнительная Vite-сборка пересеклась с Gradle и была отклонена Vite lock;
финальное сравнение выше выполнено последовательно. Старый тест ожидал abort
уже завершённого запроса; заменён проверками отмены действительно активных запросов.

## Не проверено и оставлено

Реальный A51/сопряжение, браузер после этих правок и lint повторно не прогонялись;
эмулятор задаче A54 не требуется и не запускался. Android Chrome/iOS Safari,
физический Google TV, 4K HDR и гостевая Wi-Fi сеть → A02, не проверено.

R9 (namespace/полнота генератора токенов), R11 (размер TTF), R13 (один таймер
mock на все WS и полноценная смена activeId/playback) требуют больше 10 строк,
поэтому оставлены для отдельных исправлений. R10 частично: цвет аватара и статус
connecting/pairing ещё требуют доработки; R14 частично: генератор продолжает
писать src/tokens.css, старые сырые логи сохранены как исторические свидетельства.
Периодический 30-секундный reconnect на молчащем WS — простой способ проверки
живости без добавления неоговорённого ping-сообщения в протокол.

Изменены: Gradle app/settings/version catalog, AGENTS/README/спека 15,
web build/config/client/router/i18n/mock/validator/styles, тесты и это дополнение.
Исходные типы/фикстуры A50 изменены только самим merge A50; корневые untracked
package.json/pnpm-lock.yaml/node_modules не тронуты. Коммит — без push.
