# W7 — ревью 70eab48: гонка отмены в HttpCalls.execute

Дата: 2026-11-30. Объект: коммит `70eab48`, ветка `contributor/w6-rv-a52` (родитель `503dd59`). Проверены `core/network/.../HttpCalls.kt`, `app-tv/.../HttpApkTransportTest.kt`, все места вызова общего `execute` и [отчёт автора](../../checks/2026-11-30-a37-cancel-flake.md). Исходный код не изменялся.

**Вердикт: мержить.** Блокирующих и существенных находок нет. Исправление устраняет описанную гонку, не меняет обработку обычных I/O-ошибок и тайм-аутов OkHttp, а тест стал событийным и по-прежнему требует именно прерывания заблокированного чтения. Есть одно низкое замечание к точности формулировок (R1), оно не относится к корректности исправления.

## Проверки по заданию

| Пункт | Результат |
| --- | --- |
| 1. Порядок отмены job | Рассуждение верно для закреплённых `kotlinx.coroutines 1.11.0`. `currentCoroutineContext()` в `HttpCalls.kt:36` принадлежит `ScopeCoroutine` области `coroutineScope`, а не последующему `withContext`. `JobSupport` сначала переводит родительский job в cancelling, затем вызывает `notifyCancelling` для детей. Поэтому, когда дочерний hook делает `call.cancel()` из-за отмены области, `context.ensureActive()` уже обязан бросить `CancellationException`, даже если job читающего `withContext` ещё не получил отмену. На порядок hook → `withContext` среди детей исправление фактически не полагается: достаточно более ранней смены состояния родителя. `launch(UNDISPATCHED)` доходит до `awaitCancellation()` перед началом запроса, поэтому hook зарегистрирован и его `finally` выполняется при последующей отмене. |
| 2. Обычный `IOException` и тайм-аут OkHttp | Поведение сохранено. В первом `catch` (`executeAsync`) новый `context` обозначает тот же job, который раньше возвращал непосредственный `currentCoroutineContext()`. Во втором `catch` при активной области `ensureActive()` также ничего не делает, исходный `IOException` пробрасывается. Собственный call/read timeout OkHttp отменяет `Call`, но не coroutine job, поэтому `InterruptedIOException`/другой I/O-сбой по-прежнему не подменяется отменой. |
| 3. Новые гонки и утечки | Не найдены. `response.use` охватывает весь `withContext`, включая exceptional exit; внешний `finally` всегда отменяет hook, а `coroutineScope` ждёт завершения его детей. `Call.cancel()` идемпотентен. При отмене чтение разблокируется, response закрывается, hook завершается; новых потоков, scope или владельцев ресурса не добавлено. Замена проверяемого job не создаёт нового окна между `call.cancel()` и проверкой. |
| 4. Детерминированность и сила теста | `HttpApkTransportTest.kt:67-97`: `CompletableDeferred` подтверждает вход в `Source.read`, затем чтение ждёт только `EventListener.canceled` через `CountDownLatch` и бросает `IOException("Canceled")`. `Thread.sleep`, polling и `delay` отсутствуют. Тайм-ауты 10/15 с — сторожа неудачи, а не условие успеха. Без `call.cancel()` latch не открывается, поэтому пройти за счёт обычного завершения загрузки нельзя. `cancelAndJoin` ждёт фактического завершения, частичный APK проверяется на удаление. Ускользнувший `IOException` отменил бы родительский `runBlocking` через дочерний `launch`, поэтому проверка не ослаблена, хотя один `task.isCancelled` сам по себе тип завершения не различает. |
| 5. Другие вызовы `execute` | `rg` нашёл 10 мест в 9 файлах-потребителях: `UpdateChecker.kt` (2), `SubtitleFetcher.kt`, `ImdbRatings.kt`, `TmdbCatalogProvider.kt`, `JackettJsonSearchProvider.kt`, `HttpTorrentFileFetcher.kt`, `TorrServerEngine.kt`, `GoogleDrive.kt`, `GoogleOAuth.kt`. Сигнатура и типы ошибок не изменились; обработчики `IOException` остаются применимы, `CancellationException` им не перехватывается. Отдельных прямых production-вызовов `Call.execute()`/`executeAsync()` вне общей обёртки не найдено; два прямых `execute()` относятся к live-тесту TorrServer и не затронуты. |

## Находка

### R1 — низкая: две неточности в пояснениях, не в поведении

- `docs/checks/2026-11-30-a37-cancel-flake.md:9` называет `RealCall.canceled` в OkHttp 5.5.1 plain-полем. В исходнике этой версии оно объявлено `@Volatile private var canceled`. На исправление это не влияет: оно опирается на порядок отмены job, а новый тест — на синхронный callback и latch, не на видимость `isCanceled()`.
- Комментарий `HttpApkTransportTest.kt:82-84` и отчёт говорят, что тестовые тайм-ауты сработают задолго до границы latch в 15 с. Собственный негативный контроль автора в том же отчёте длился 15,1 с: при сломанной разблокировке `runBlocking` ждёт дочерний blocking `Source`, несмотря на `withTimeout(10_000)`. Это относится только к диагностике сломанного сценария; успешный путь событийный и быстрый.

Формулировки стоит поправить при следующем изменении этих файлов, но задерживать merge ради этого не требуется.

## Запущенные проверки

Окружение: OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, kotlinx.coroutines 1.11.0, OkHttp 5.5.1, Git 2.56.1. Время +05:00. `./gradlew --stop` не выполнялся.

| Команда / проверка | Результат |
| --- | --- |
| `./gradlew :core:network:test :app-tv:testDebugUnitTest --tests '*HttpApkTransportTest*'`, 18:42:50–18:42:51 | exit 0, `BUILD SUCCESSFUL in 1s`; `:core:network:test` — `NO-SOURCE`, `:app-tv:testDebugUnitTest` — `FROM-CACHE` |
| Та же команда с `--rerun`, 18:43:50–18:44:00 | exit 0, `BUILD SUCCESSFUL in 9s`, тестовая задача выполнена, не взята из кеша |
| JUnit XML после `--rerun` | `HttpApkTransportTest`: 5 тестов, 0 failures, 0 errors, 0 skipped; `cancellationInterruptsBlockedRead` — 0,006 с. В `system-err` остаётся известное предупреждение Android unit test о `android.util.Log.isLoggable`, падением не является |
| `git diff --check 70eab48^ 70eab48` | exit 0 |
| Поиск `sleep`/`delay` в изменённом тесте | совпадений нет |

Не запускались: полный `./gradlew test`, тесты остальных модулей-потребителей, live network, эмулятор и сборка APK; изменение и заданный сценарий относятся к JVM. Аппаратная проверка не требуется и не заявляется (→ A02, не проверено). Существующие untracked `node_modules/`, `package.json`, `pnpm-lock.yaml` не затронуты; изменён только этот отчёт.
