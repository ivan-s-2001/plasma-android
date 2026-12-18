# Отчёт SYNC-B2-COLD-CACHE: персистентный кеш публикаций B2 и параллельное чтение цепочек

- **Дата:** 2026-12-16
- **Ветка:** `b2-cold`
- **Основание:** решение владельца 2026-12-16 ([11-decisions.md](../11-decisions.md)), исследование [startup-sync-freshness-2026-12.md](../research/startup-sync-freshness-2026-12.md) §1.2, §4 «Вариант D», контракт [22-sync-contract.md](../22-sync-contract.md#файловые-облака-b2).

## Что сделано

1. **Персистентный дисковый кеш неизменяемых объектов B2 ([B2ObjectCache.kt](../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/B2ObjectCache.kt)):**
   - В общем слое `:providers:sync:object-store` реализован `B2CacheStore` / `B2ObjectCache`, работающий для всех файловых провайдеров B2 (**Google Drive, OneDrive, Яндекс Диск**).
   - **Изоляция:** иерархия `<cacheDir>/sync-b2-cache/<providerId>/<sha256(credentialId)>/<sha256(namespace)>/<sha256(fileId)>.bin`. Разные провайдеры, аккаунты (`credentialId`) и пространства имён (`b2-heads`, `b2-<group>`) физически изолированы и не смешиваются при смене группы или аккаунта.
   - **Целостность:** бинарная обёртка с магическим заголовком `PB2C`, версией `1`, точным `fileId`, SHA-256 полезной нагрузки и точным размером; запись атомарная (через временный файл + `ATOMIC_MOVE`). При каждом чтении проверяется SHA-256, а затем вызывающая сторона выполняет полную валидацию формата (`CloudFileWire.decodeGzipped` + проверка `group`/`logicalName` для публикаций, `CloudFolderDestination.decode` для `b2-heads`). Повреждённые или невалидные записи немедленно удаляются и перекачиваются из облака.
   - **Инвалидация:** при каждом `LIST` вызывается `retain(namespace, visibleIds)` — файлы, исчезнувшие из облака, удаляются с диска. При выходе (`signOut`/`revoke`) провайдер очищает свой каталог через `clearProvider(id)`.
   - **Ограничение размера:** `DEFAULT_MAX_BYTES = 32 MiB` (общий потолок на все B2-провайдеры). Обоснование: типичный сжатый полный снимок библиотеки ТВ занимает ~100–300 КиБ, дельта — ~1–5 КиБ (4 ТВ × 3 облака ≈ 3–4 МиБ); 32 МиБ даёт запас даже для крупных многочастных снимков (предел распакованного тела — 32 МиБ) и не нагружает флеш-память недорогих приставок Android TV (8 ГБ). Вытеснение — LRU по `lastModified`; записи крупнее потолка пропускаются без сбоя обмена.
   - **Размещение:** `context.cacheDir.resolve("sync-b2-cache")` в [AppContainer.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt) — вне Android Auto Backup (`cacheDir` не бэкапится, `allowBackup="false"`), не синхронизируется, весь дисковый ввод-вывод выполняется на `ioDispatcher`.
2. **Параллельное чтение цепочек, частей и указателей B2 ([CloudPublications.kt](../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt), [CloudFolderDestination.kt](../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudFolderDestination.kt)):**
   - Переиспользована существующая константа `TRANSFER_PARALLELISM = 8` (`:core:sync`).
   - В `CloudPublications.exchangeOnce()` и `readChain()` чтение цепочек разных издателей и дельт внутри каждой цепочки выполняется параллельно в `coroutineScope` через общий `Semaphore(TRANSFER_PARALLELISM)`, с сохранением строгого детерминированного порядка сборки цепочек (`base`, затем `delta` по возрастанию номера) и последовательного слияния в `coverage`.
   - В `CloudFileWire.readWithBytes()` части многочастных публикаций (`envelope.parts`) читаются параллельно через тот же `Semaphore` с сохранением порядка конкатенации и проверкой SHA-256 конверта.
   - В `CloudFolderDestination.active()` отсутствующие в кеше указатели `b2-heads` читаются параллельно с тем же ограничением `TRANSFER_PARALLELISM` и кешируются на диске.
   - Фиксированные таймауты не добавлялись (решение владельца); отмена корутины штатно прерывает параллельное чтение без проглатывания `CancellationException`.
3. **Подключение ко всем файловым провайдерам B2:**
   - [GoogleDriveProvider.kt](../../providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveProvider.kt), [OneDriveProvider.kt](../../providers/sync/onedrive/src/main/kotlin/app/plasmatv/providers/sync/onedrive/OneDriveProvider.kt), [YandexDiskProvider.kt](../../providers/sync/yandex-disk/src/main/kotlin/app/plasmatv/providers/sync/yandexdisk/YandexDiskProvider.kt) принимают `cacheStore: B2CacheStore? = null`, передают `cacheStore.forCredential(id, credentialId)` в `CloudFolderDestination` и вызывают `cacheStore.clearProvider(id)` при `signOut`/`revoke`.
4. **Тесты и замеры:**
   - [B2ColdExchangeMeasurementTest.kt](../../providers/sync/object-store/src/test/kotlin/app/plasmatv/providers/sync/objectstore/B2ColdExchangeMeasurementTest.kt) — замер «до» и «после» на подменном хранилище (seed + 3 ТВ, 25 публикаций, задержка 25 мс на сетевой запрос).
   - [B2PublicationCacheAndParallelTest.kt](../../providers/sync/object-store/src/test/kotlin/app/plasmatv/providers/sync/objectstore/B2PublicationCacheAndParallelTest.kt) (8 тестов): кеш-попадание без GET после перезапуска, удаление из кеша при исчезновении файла из LIST, восстановление после повреждённого кеша (битовый сбой SHA-256, обрезка файла, валидная обёртка с невалидным телом публикации, повреждённый `b2-heads`), вытеснение по потолку размера (LRU) и пропуск сверхлимитных записей, изоляция при смене группы/аккаунта и `clearProvider`, ограниченное параллельное чтение с инвертированными задержками и многочастными публикациями, чистая отмена корутины.
5. **Документация:**
   - Точечно обновлён [docs/22-sync-contract.md](../22-sync-contract.md#файловые-облака-b2) (кеш публикаций и указателей B2, параллельное чтение).
   - Обновлён реестр [docs/agents/shared-components.md](../agents/shared-components.md) (добавлен `B2CacheStore` / `B2ObjectCache`).

## Замер до / после

Стенд: `B2ColdExchangeMeasurementTest.measureColdExchangeScenarios` — подменное хранилище с реалистичной группой (seed + 3 ТВ: `tv-a` 1 full + 8 delta, `tv-b` 1 full + 8 delta, `tv-c` 1 full + 4 delta + `tv-d` 1 full = 25 публикаций + 1 указатель `b2-heads`), фиксированная задержка 25 мс на каждый сетевой запрос (`LIST`/`GET`).

| Сценарий | До: LIST | До: GET | До: всего LIST+GET | До: время (25 мс/запрос) | После: LIST | После: GET | После: всего LIST+GET | После: время (25 мс/запрос) | Ускорение |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Пустой кеш (первый холодный обмен) | 2 | 26 | 28 | 715 мс | 2 | 26 | 28 | **191 мс** | **3,7×** |
| Холодный рестарт процесса, без новых изменений в облаке | 2 | 26 | 28 | 714 мс | 2 | **0** | **2** | **58 мс** | **12,3×** |
| Холодный рестарт процесса + 2 новые дельты с другого ТВ (и 1 PUT с `putChecked`) | 2 | 29 | 31 | 789 мс | 2 | **3** (2 дельты + 1 `putChecked`) | **5** | **109 мс** | **7,2×** |

В пересчёте на типичную задержку Google Drive API (~250 мс на запрос): холодный рестарт без изменений сокращается с ~7 с до ~0,5 с, с 2 новыми дельтами — с ~7,8 с до ~1,1 с, а первый запуск с пустым кешем — с ~7 с до ~1,9 с.

## Что проверено

Все прогоны выполнены 2026-12-16 на локальной JVM (живые облака, эмулятор и физические ТВ не использовались).

- **Замер «до» (до внесения изменений в production-код):**
  `./gradlew :providers:sync:object-store:test --tests '*B2ColdExchangeMeasurementTest*' --rerun-tasks --info`
  - Вывод: `empty-cache: LIST=2 GET=26 total=28 timeMs=715`, `cold-restart-no-changes: LIST=2 GET=26 total=28 timeMs=714`, `cold-restart-2-new-deltas: LIST=2 GET=29 total=31 timeMs=789`.
- **Замер «после» и целевые тесты `:providers:sync:object-store:test`:**
  `./gradlew :providers:sync:object-store:test --rerun-tasks --info`
  - Код выхода: `0` (`BUILD SUCCESSFUL`), время: `6s` (21 тест, 0 failures).
- **Мутационные проверки (каждая мутация откатана сразу после проверки):**
  1. Убрана проверка SHA-256 в `B2CacheStore.decodeEntry()` → `./gradlew :providers:sync:object-store:test --tests '*B2PublicationCacheAndParallelTest*' --rerun-tasks` → код выхода `1` (`BUILD FAILED`, `5s`), упал `corruptedCacheEntryIsDeletedAndRedownloaded`.
  2. Убран вызов `diskCache.retain(cacheNamespace, visibleIds)` в `CloudPublications.exchangeOnce()` → код выхода `1` (`BUILD FAILED`, `5s`), упал `deletedCloudFileIsPurgedFromCache`.
  3. Изменён `Semaphore(TRANSFER_PARALLELISM)` на `Semaphore(1)` в `CloudPublications.exchangeOnce()` → код выхода `1` (`BUILD FAILED`, `7s`), упал `parallelReadBoundsConcurrencyAndPreservesChainOrder`.
- **Полный прогон проверки (в переднем плане):**
  `time ./gradlew :core:sync:test :providers:sync:object-store:test :providers:sync:google-drive:test :providers:sync:onedrive:test :providers:sync:yandex-disk:test :app-tv:testDebugUnitTest :app-tv:lintDebug`
  - Код выхода: `0` (`BUILD SUCCESSFUL`), время: `15m18.160s` (159 задач: 87 executed, 69 from cache, 3 up-to-date).
  - Сводка XML:
    - `:core:sync:test`: 59 тестов, 0 failures, 0 errors.
    - `:providers:sync:object-store:test`: 21 тест, 0 failures, 0 errors.
    - `:providers:sync:google-drive:test`: 101 тест, 0 failures, 0 errors, 1 skipped (live-тест без внешних ключей).
    - `:providers:sync:onedrive:test`: 33 теста, 0 failures, 0 errors.
    - `:providers:sync:yandex-disk:test`: 31 тест, 0 failures, 0 errors.
    - `:app-tv:testDebugUnitTest`: 1304 теста, 0 failures, 0 errors.
    - `:app-tv:lintDebug`: прошёл без ошибок.

## Что НЕ проверено

- Живые облака (Google Drive, OneDrive, Яндекс Диск) не трогались по условию задачи.
- Эмулятор `tv34` и физические ТВ не запускались (UI не менялся; аппаратные пункты → A02, не проверено).

## Версии инструментов и зависимостей

- JDK: OpenJDK `21.0.13.1` (2026-11-17)
- Gradle: `9.9.1`
- Kotlin: `2.4.21`
- Зависимости проекта: [gradle/libs.versions.toml](../../gradle/libs.versions.toml)

## Риски и оставшиеся вопросы

- Если Android очистит `context.cacheDir` при нехватке места на устройстве, следующий холодный обмен прозрачно перекачает цепочки параллельно (без потери данных) и снова заполнит кеш.
- Дисковые ошибки (`IOException`) при чтении/записи кеша обрабатываются как промах и никогда не срывают синхронизацию.
- Открытых вопросов нет.

## Изменённые файлы

- [providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/B2ObjectCache.kt](../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/B2ObjectCache.kt) (новый)
- [providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt](../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt)
- [providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudFolderDestination.kt](../../providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudFolderDestination.kt)
- [providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveProvider.kt](../../providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveProvider.kt)
- [providers/sync/onedrive/src/main/kotlin/app/plasmatv/providers/sync/onedrive/OneDriveProvider.kt](../../providers/sync/onedrive/src/main/kotlin/app/plasmatv/providers/sync/onedrive/OneDriveProvider.kt)
- [providers/sync/yandex-disk/src/main/kotlin/app/plasmatv/providers/sync/yandexdisk/YandexDiskProvider.kt](../../providers/sync/yandex-disk/src/main/kotlin/app/plasmatv/providers/sync/yandexdisk/YandexDiskProvider.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt)
- [providers/sync/object-store/src/test/kotlin/app/plasmatv/providers/sync/objectstore/B2ColdExchangeMeasurementTest.kt](../../providers/sync/object-store/src/test/kotlin/app/plasmatv/providers/sync/objectstore/B2ColdExchangeMeasurementTest.kt) (новый)
- [providers/sync/object-store/src/test/kotlin/app/plasmatv/providers/sync/objectstore/B2PublicationCacheAndParallelTest.kt](../../providers/sync/object-store/src/test/kotlin/app/plasmatv/providers/sync/objectstore/B2PublicationCacheAndParallelTest.kt) (новый)
- [docs/22-sync-contract.md](../22-sync-contract.md)
- [docs/agents/shared-components.md](../agents/shared-components.md)
- [docs/reviews/SYNC-B2-COLD-CACHE.md](SYNC-B2-COLD-CACHE.md) (этот отчёт)
