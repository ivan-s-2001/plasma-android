# SEC-PS-HTTP — транспорт и вход Plasma Sync на ТВ

Дата: 2026-12-07. Ветка `contributor/sec-plasma-sync-http`. Основание: [проверка PS-T4-DESIGN](PS-T4-DESIGN.md#найдено-в-коде-не-исправлялось), [контракт синхронизации](../../22-sync-contract.md#требования-к-self-hosted-протоколу-сервер-в-другом-репозитории).

## Изменения

| Коммит | Изменение |
| --- | --- |
| `565edf8` | Проверка HTTP IP-литералов до вызова OkHttp и канонизация разрешённого адреса. Для HTTP через DNS каждый адрес в ответе должен входить в разрешённые диапазоны. |
| `f104d0a` | Публичный адрес по HTTP возвращает `SyncError.HTTPS_REQUIRED` для литерала и DNS-ответа. |
| `d7d1182` | При 429 в `/v1/info` или `/v1/login` вход сразу возвращает `PlasmaSyncRateLimitFailure` с `retryAfterSeconds`. Фоновый обмен сохраняет повтор по `Retry-After`. |
| `564d685` | `SettingsRepository.setPlasmaSyncServer` сохраняет имя из DNS-SD и очищенный URL в SHARED. `AppSettings.plasmaSyncName` отдаёт имя при совпадении адреса. |
| `99495d2` | Сохранён DNS для валидной метки из 32 шестнадцатеричных символов. Android probe проверяет политику IP-литералов. |
| `107b78a` | Тест с двумя ТВ за одним IP использует возвращённый `Retry-After` на стороне вызывающего кода. |

HTTP разрешён для RFC 1918, loopback, link-local, IPv6 ULA `fc00::/7` и CGNAT `100.64.0.0/10`. IPv4-mapped IPv6 проверяется как вложенный IPv4. Литералы разбирает IPAddress с поддержкой `inet_aton`; запрос использует уже проверенный канонический адрес. Для имён существующий DNS-гейт проверяет адреса, из которых OkHttp строит маршрут. Отдельная проверка `/v1/info` не разрешает последующий `/v1/login` на другой адрес из повторного DNS-ответа.

В имени и URL SHARED находятся только данные для отображения и выбора сервера. Для ручного адреса применяется название «Plasma Sync». Пароль используется для входа, выданный токен остаётся в DEVICE-хранилище Keystore.

## Стенд

JDK 21.0.13.1+2, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, SDK android-37.0. OkHttp, MockWebServer и okhttp-tls 5.5.1, IPAddress 5.6.2 ([лицензия в APK](../../../app-tv/src/main/assets/licenses/ipaddress-5.6.2.txt)). TV probe использовал Go 1.27.4 и сервер Plasma Sync ревизии `4a9a03c`. Эмулятор `tv34`, API 34 x86, Android Emulator 37.2.13.0.

## Регрессия

- JVM и MockWebServer. Публичные IPv4, IPv6, IPv4-mapped и IPv4 в старых формах отклонены при `requestCount = 0`. Частные литералы дошли до MockWebServer. HTTPS к публичным литералам прошёл с проверкой имени в сертификате. Тестовые сокеты подключались только к loopback. Раздельно проверены смешанный DNS-ответ и смена DNS-ответа между проверкой сервера и входом.
- Контрольная мутация 2026-12-07 в 09:00 UTC. После временного удаления проверки разрешённых диапазонов для литерала команда `./gradlew :providers:sync:plasma-sync:test --tests '*PlasmaSyncHttpTest.httpRejectsNonPrivateLiteralsBeforeOpeningSocket'` завершилась с кодом 1 за 2,9 с. Вывод: `1 test completed, 1 failed`, упал тест отказа для публичного литерала. Исходник восстановлен.
- Юнит-тест входа проверяет отказ при 429 на каждом из двух запросов с передачей `Retry-After: 2` вызывающему коду и без повтора. Тест обмена проверяет прохождение адреса и имени через два маршрута и удаление записей.

## Прогоны

Все команды выполнены 2026-12-07. Время начала указано в UTC. `main` влит без конфликтов коммитом `6cd3404`. Повторный `git merge main` перед коммитом отчёта вернул `Already up to date`.

| Начало | Команда | Код выхода и время | Вывод |
| --- | --- | --- | --- |
| 09:05 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0, 42,8 с | `BUILD SUCCESSFUL`, 205 задач. Lint: 0 ошибок, 41 предупреждение, 1 подсказка. |
| 09:06 | `./gradlew :app-tv:assembleDebugAndroidTest` | 0, 16,0 с | `BUILD SUCCESSFUL`, APK тестов собран. |
| 09:06 | `python3 tools/check-plasma-sync.py --binary /tmp/sec-ps-http-server --serial emulator-5672 --port 18173` | 0, 16,0 с | `INSTRUMENTATION_CODE: 0`, `httpLiteralPolicy=true`, `mdnsFound=true`, `sharedServerName=true`, `loginAndKeystoreRestore=true`, `addressEditClearsDeviceGrant=true`. |
| 09:07 | `PLASMA_SYNC_TEST_BINARY=/tmp/sec-ps-http-server ./gradlew :providers:sync:plasma-sync:test` | 1, 4,9 с | Второй вход с того же IP получил 429 и вернул ошибку вызывающему коду. Тест обновлён под новый контракт. |
| 09:07 | Повтор JVM-прогона с `PLASMA_SYNC_TEST_BINARY` | 0, 8,0 с | 18 тестов провайдера, все прошли, включая обмен с реальным сервером, восстановление, long poll и отзыв. |
| 09:07 | Финальный `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0, 4,1 с | `BUILD SUCCESSFUL`, 883 теста по XML, 0 сбоев, 5 пропусков opt-in. 3 задачи выполнены, 202 актуальны. |

Go-бинарник собран из checkout сервера командой `/tmp/plasma-toolchain/go/bin/go build -o /tmp/sec-ps-http-server ./cmd/plasma-sync` за 0,35 с с кодом 0. AVD запущен командой `"$ANDROID_HOME/emulator/emulator" -avd tv34 -port 5672 -read-only -no-snapshot -no-window -no-audio -gpu swiftshader_indirect` и остановлен после прогона.

## Границы проверки

Отображение ошибок и обратного отсчёта в новой ТВ-панели относится к T4. Макеты, фокус новой панели и публичный сервер через Интернет в этом прогоне не проверялись. Физический Google TV, 4K HDR и читаемость с дивана → A02, не проверено.

## Изменённые файлы

- [Провайдер Plasma Sync](../../../providers/sync/plasma-sync/) — клиент, провайдер, тесты HTTP, тест с Go-сервером, зависимости и описание API.
- [Реестр SHARED](../../../core/sync/src/main/kotlin/app/plasmatv/core/sync/Protocol.kt) и [проверка обмена](../../../core/sync/src/test/kotlin/app/plasmatv/core/sync/SyncCoreTest.kt).
- [Настройки](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/SettingsRepository.kt), [обработка адреса и имени](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/PlasmaSyncSettings.kt), [DNS-SD](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/PlasmaSyncDiscovery.kt), [JVM-тесты настроек](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/) и [Android probe](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/remote/settings/PlasmaSyncProbe.kt).
- Сопоставление ошибок в [настройках](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt) и [онбординге](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt), строки RU/EN.
- [Каталог версий](../../../gradle/libs.versions.toml), [уведомления об открытом ПО](../../../THIRD_PARTY_NOTICES.md) и [контракт синхронизации](../../22-sync-contract.md).

## Раунд 2

Дата 2026-12-07. Основание — [ревью REV-SEC-PS-HTTP](../reviews/REV-SEC-PS-HTTP.md). `git merge main` вернул `Already up to date`, ревизия `34db93f` входит в ветку.

- `ffdc27b` — CGNAT `100.64.0.0/10` требует HTTPS по правилам транспорта от 2026-12-01. Тест проверяет литералы `100.64.0.1` и `100.127.255.254` и DNS-ответ с CGNAT-адресом: `HTTPS_REQUIRED`, 0 открытых сокетов и 0 запросов. Изменены [клиент, тесты и README провайдера](../../../providers/sync/plasma-sync/) и [контракт синхронизации](../../22-sync-contract.md).
- `bd391ce` — вход с телефона при HTTP 429 сразу возвращает `RATE_LIMITED` с `retryAfterMs` при наличии `Retry-After`. Телефон показывает время ожидания на RU/EN. Сообщение с паузой согласуется со сценарием ТВ из T4 и позволяет показать задержку даже когда она превышает тайм-аут команды пульта. Изменены [адаптер и обработчик команд](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/settings/), [веб-пульт и его тест](../../../remote-web/src/), [Android-проба](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/remote/settings/PlasmaSyncProbe.kt) и [контракт пульта](../../15-phone-remote.md).
- `0941878` — отдельный тест требует `INVALID_DATA` до DNS и открытия сокета для некорректных числовых хостов. Для M4, M5 и M10 сохранены пробы из `dca98bf`. [Транспортные пробы](../../../providers/sync/plasma-sync/src/test/kotlin/app/plasmatv/providers/sync/plasmasync/PlasmaSyncHttpBypassTest.kt), [проверка ввода](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/PlasmaSyncAddressBypassTest.kt).

### Мутации

Каждая мутация применялась отдельно к рабочей копии. После проверки исходник восстанавливался. Сетевые пробы использовали сокеты, перенаправленные на loopback. Время начала указано в UTC.

| Начало | Мутация | Команда | Код и время | Проверка упала |
| --- | --- | --- | --- | --- |
| 09:20:39 | M3, снят отказ для некорректных числовых хостов | `./gradlew :providers:sync:plasma-sync:test --tests '*PlasmaSyncHttpBypassTest.malformedNumericHostsAreRejectedBeforeRouting'` | 1, 2,8 с | Для `08.8.8.8` получен `SENT`, ожидался `INVALID_DATA`. |
| 09:20:42 | M4, удалён `proxy(Proxy.NO_PROXY)` | `./gradlew :providers:sync:plasma-sync:test --tests '*PlasmaSyncHttpBypassTest.inheritedProxyIsNeverUsed'` | 1, 2,0 с | Сокет выбрал адрес тестового прокси вместо адреса сервера. |
| 09:20:44 | M5, включены редиректы | `./gradlew :providers:sync:plasma-sync:test --tests '*PlasmaSyncHttpBypassTest.redirectsToPublicTargetsAreNeverFollowed'` | 1, 11,7 с | Получен `TIMEOUT` после попытки продолжить запрос, ожидался немедленный `INVALID_DATA`. |
| 09:20:56 | M10, снята проверка литерала при вводе адреса | `./gradlew :app-tv:testDebugUnitTest --tests '*PlasmaSyncAddressBypassTest.typedPublicHttpLiteralsAreRejected'` | 1, 4,3 с | Неканонический публичный литерал принят, ожидался `null`. |

### Проверки

Стенд прежний. Для веб-тестов Node 24.15.0, pnpm 12.5.1, Vitest 5.1.2. Метаданные Go-бинарника подтвердили Go 1.27.4 и ревизию сервера `4a9a03c` без локальных изменений.

| Начало (UTC) | Команда | Код и время | Вывод |
| --- | --- | --- | --- |
| 09:18:43 | `./gradlew :providers:sync:plasma-sync:test --tests '*PlasmaSyncHttp*Test'` | 0, 2,9 с | HTTP-тесты прошли после запрета CGNAT. |
| 09:19:33 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest` | 0, 64,1 с | `BUILD SUCCESSFUL`, оба APK собраны. |
| 09:19:46 | `pnpm --dir remote-web test` | 0, 12,6 с | 366 тестов прошли, включая показ времени ожидания на RU/EN. |
| 09:19:50 | `python3 tools/check-plasma-sync.py --binary /tmp/sec-ps-http-server --serial emulator-5672 --port 18173` | 0, 19,1 с | `tv34`, `INSTRUMENTATION_CODE: 0`, `phoneLoginRateLimit=true`. Через обработчик команды пульта проверены отказ с неверным паролем, 429 с временем ожидания, успешный вход после паузы и восстановление из Keystore. |
| 09:21:06 | `PLASMA_SYNC_TEST_BINARY=/tmp/sec-ps-http-server ./gradlew :providers:sync:plasma-sync:test` | 0, 8,0 с | 27 тестов, 0 сбоев и пропусков. |
| 09:21:14 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0, 4,5 с | `BUILD SUCCESSFUL` после восстановления исходников. По XML 895 тестов, 0 сбоев, 5 opt-in пропусков. Все пробы ревью прошли. Lint: 0 ошибок, 41 предупреждение и 1 подсказка. |

`tv34` запущен той же командой, что в первом раунде, и остановлен через `adb -s emulator-5672 emu kill`. После остановки `adb devices` показал пустой список.

За пределами прогона — ручной сценарий в браузере физического телефона, публичный сервер через Интернет и находки P3 из ревью. Физический Google TV, 4K HDR → A02, не проверено.
