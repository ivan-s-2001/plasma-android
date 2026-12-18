# FIX-PS-T1 — исправления после ревью Plasma Sync TV

Дата: 2026-12-07. Ветка `contributor/w12-pst1`. Ревью [REV-PS-T1](../reviews/REV-PS-T1.md).

## Исправления и границы

- **P2, `64dba66`.** Проверка структуры перед чтением полей ответа переводит отсутствующие и повреждённые данные в `SyncFailure(INVALID_DATA)`. Это охватывает голову, страницу пакетов, long-poll, данные сервера и лимиты. Исходный тест из `e8439b8` оставлен без изменений.
- **P1, `98fa120`.** MockWebServer проверяет запрет HTTP с публичным адресом в DNS-ответе, в том числе в смешанном ответе с частным адресом. DNS-гейт передаёт отказ через `IOException` в асинхронный callback OkHttp, клиент возвращает `INVALID_DATA`. Виртуальное время фиксирует ожидание `Retry-After` и ровно одну повторную попытку после 429.
- Файл `docs/agents/tasks/PS-T1.md` отсутствует в ветке и в `main`. Приёмка взята из [плана T1, §8](../../research/plasma-sync-server.md#8-план-задач). У T1 есть JVM-сценарии конкурирующих публикаций и второго маршрута рядом с Drive. Поэтому оба проверены в T1 и в T5 не перенесены. Также добавлены проверка потери ACK с восстановлением после перезапуска и проверка переигрывания страницы после сбоя записи курсора. `revoked` и чужой `serverId` покрыты в тестах модуля.
- **P3, `90e4dc7` и `debed39`.** В `plasma-sync` на `099d8c3` responder `internal/discovery/mdns.go` публикует `protocol=1` и `serverId`. Объявленное поле TXT `version` имеет приоритет. Для актуального responder ТВ читает версию сборки через `GET /v1/info` без учётных данных, с отдельным таймаутом 1 с и сверкой `serverId` с TXT. Тесты проверяют приоритет TXT, сверку идентичности и поведение при таймауте или недоступности. Репозиторий сервера остался на `099d8c3`.
- В `791504d` влит `main` на `9f0854b`. При разрешении конфликта в `AppContainer.kt` сохранены общий экземпляр Room, проверка карантина для Drive и фабрика Plasma Sync. После появления A16 в `main` добавлен merge `5477cd9` на `4aea97d`. Ветка исправлений сохраняет исходные коммиты, включая базу ветки `contributor/w12-pst2`.

## Мутации

2026-12-07 после первого слияния с `main`. Для каждой строки применено одно изменение из §5 ревью, запущено `./gradlew :providers:sync:plasma-sync:test`, затем восстановлен исходник. Поймано **10 из 10** против **1 из 10** в ревью. Каждый ненулевой результат ниже получен из-за падения теста.

| Мутация | Выход | Время, с | Тест |
| --- | ---: | ---: | --- |
| M1. Убрать повтор QUOTA | 1 | 28,26 | `quotaWithRetryAfterWaitsAndRetriesOnlyOnce` |
| M2. Отключить DNS-гейт | 1 | 4,34 | `httpRejectsMixedPrivateAndPublicDnsAnswersBeforeSendingRequest` |
| M3. Пропустить сверку `expectedServerId` | 1 | 4,08 | `mismatchedInfoInvalidatesGrantBeforeAuthenticatedRequest` |
| M4. 507 больше не QUOTA | 1 | 3,43 | `protocolUnknownFieldsDigestErrorsAndCancellation` |
| M5. Снять верхнюю границу `seq` | 1 | 3,58 | `packetBeyondCutIsRejectedBeforeDelivery` |
| M6. Не запоминать ревизию пустой головы | 1 | 2,93 | `competingPublicationsOnlyCommitTheFirstHead`, `lostCommitAckIsRecoveredAfterRestartUsingTheSameStaging`, `interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence` |
| M7. Запрашивать собственные пакеты при обмене | 1 | 3,48 | `interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence` |
| M8. Убрать вызов `identityChanged()` | 1 | 4,61 | `addressPolicyAndIdentityMismatch` |
| M9. Разрешить сегмент `[^/]{1,128}` | 1 | 3,60 | `generationCannotInjectQueryDelimitersIntoPacketRequest` |
| M10. Сохранять прежний курсор | 1 | 3,58 | `interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence` |

## Проверки

Linux x86_64, OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1, OkHttp и MockWebServer 5.5.1, Coroutines 1.11.0, Android SDK 37, Android Emulator 37.2.13. Бинарник сервера собран из `099d8c3` через Go 1.27.4.

| Команда (2026-12-07) | Выход | Время, с | Результат |
| --- | ---: | ---: | --- |
| `./gradlew :providers:sync:plasma-sync:test --tests '*MalformedResponse*'` | 0 | 9,20 | Исходный тест с отсутствующим `ancestors` прошёл после P2 |
| `./gradlew :providers:sync:plasma-sync:test :providers:sync:google-drive:test` | 0 | 7,58 | JVM-тесты обоих провайдеров прошли, тест с Go-сервером пропущен без переменной |
| `go build -o <временный бинарник> ./cmd/plasma-sync` | 0 | 0,70 | Собран сервер из отдельного репозитория |
| `go test ./internal/discovery` в репозитории сервера | 0 | 0,42 | Тесты responder прошли |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` с `PLASMA_SYNC_TEST_BINARY` | 0 | 141,54 | После первого merge. 826 JVM-тестов, 4 пропуска, 0 ошибок и падений. Тест обмена с Go-сервером прошёл. APK собран, lint выдал 0 ошибок, 35 предупреждений и 1 подсказку |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug -PplasmaSyncEnabled=true` с `PLASMA_SYNC_TEST_BINARY` | 0 | 101,69 | После второго merge. 843 JVM-теста, 4 пропуска, 0 ошибок и падений. Обмен с Go-сервером прошёл. APK собран с AAR nuvio-engine 0.1.8, lint выдал 0 ошибок, 35 предупреждений и 1 подсказку |
| `adb -s emulator-5602 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` | 0 | 2,80 | `tv34`, API 34, APK после первого merge, `Success` |
| `adb -s emulator-5602 shell am start -W -n app.plasmatv.tv.debug/app.plasmatv.tv.MainActivity` | 0 | 0,72 | `tv34`, `Status: ok`, процесс остался жив, crash-буфер пуст |
| Повтор установки и запуска на `tv34` после второго merge | 0 | 2,83 + 1,06 | APK с `PLASMA_SYNC_ENABLED=true`, `Success`, `Status: ok`, основная Activity в `topResumedActivity`, crash-буфер пуст |
| `adb -s emulator-5602 emu kill` | 0 | <0,01 | Запущенный для проверки экземпляр остановлен |
| `python3 docs/agents/check-links.py docs/agents/reports/FIX-PS-T1.md` | 0 | 0,05 | Относительные ссылки разрешаются |

Промежуточные прогоны 2026-12-07 выявили ошибки в новых тестах. В `PlasmaSyncHttpTest` два теста запрашивали URL до запуска MockWebServer (выход 1 за 4,97 с). Проверка повтора публикации ошибочно требовала совпадения `expectedRevision` после рестарта (выход 1 за 3,83 с). Фикстуры исправлены, повтор публикации сверяется по паре `staging` и `blockCount`, как на сервере.

## Что осталось проверить

- Живой DNS-SD на Android в LAN, обмен двух эмуляторов по сети и реальный Drive вместе с Plasma Sync относятся к сквозному прогону T5. JVM-проверка двух маршрутов использует Drive-адаптер с хранилищем в памяти и Plasma Sync через MockWebServer.
- Временный отказ или расхождение `serverId` в `/v1/info` оставляет версию неизвестной. Версия из TXT появится у серверов, которые публикуют этот ключ.
- Физический ТВ → A02, не проверено.

## Изменённые файлы

- Модуль Plasma Sync: `PlasmaSyncClient.kt`, `PlasmaSyncDataset.kt`, `PlasmaSyncProvider.kt`, `PlasmaSyncHttpTest.kt`, `PlasmaSyncDatasetTest.kt`, `PlasmaSyncTest.kt`.
- Модуль Drive: `build.gradle.kts` и `DriveDatasetTest.kt`. Зависимость от Plasma Sync подключена только для JVM-теста двух маршрутов.
- Android TV: `PlasmaSyncDiscovery.kt`, `AppContainer.kt`, `PlasmaSyncDiscoveryTest.kt`.
- Отчёт: `docs/agents/reports/FIX-PS-T1.md`.
