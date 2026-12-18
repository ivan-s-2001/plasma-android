# Отчёт DRIVE-ROOT-CACHE: один поиск корневой папки Google Drive на обмен

- **Дата:** 2026-12-16
- **Ветка:** `drive-root`
- **Основание:** [A60-6.md](../agents/reports/A60-6.md) (пункт 3: замер 5 поисков `plasmaRoot` на обмен с отправкой и 2 без отправки).

## Что сделано

1. **Кеширование ID корневой и групповых папок в [GoogleDrive.kt](../../providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDrive.kt):**
   - В `GoogleDriveStorage` добавлен экземплярный кеш `cachedRoot` и `cachedGroups` (`namespace -> folderId`), защищённый `Mutex` (`folderLock`) — без фиксированных таймаутов (решение владельца) и без заведения нового кеша общего назначения. `FreshReadCache` и `InspectionFlights` из `:app-tv` не подошли напрямую: оба находятся в `:app-tv` (выше `:providers:sync:google-drive`), а `FreshReadCache` использует фиксированное окно свежести 5 с. `folderLock` одновременно сериализует параллельные поиски (single-flight), не удерживая блокировку на время `upload`/`listFiles` самих объектов.
   - Привязка к жизненному циклу экземпляра проверена: `DeviceAuthSession.authorize()` выдаёт новый UUID `credentialId` на каждый вход; `CloudSyncController.connection()` при смене `credentialId` переоткрывает маршрут через `SyncConnections.open()` → `GoogleDriveProvider.destination()` → новый экземпляр `GoogleDriveStorage`. Смена группы обращается к отдельному ключу `namespace` в `cachedGroups`.
2. **Восстановление после 404 / 403 по закешированному ID:**
   - При `SyncError.BOOTSTRAP_REQUIRED` (HTTP 404) или `SyncError.AUTHORIZATION` (HTTP 403 не-квота) на операциях `list`, `listNamed`, `put`/`putChecked` и создании папки группы (`makeFolder`) по закешированному ID кеш сбрасывается (`cachedRoot = null`, `cachedGroups.clear()` с проверкой совпадения устаревшего ID) и выполняется ровно один повтор с новым поиском.
   - HTTP 403 по квоте (`SyncError.QUOTA`) кеш не сбрасывает и не повторяет.
   - При конкурентном создании папки (`makeFolder`) правило выбора самой ранней копии (`orderBy = "createdTime,name"`, `firstOrNull()`) сохранено без изменений.
3. **Тесты:**
   - Обновлён замер в [DriveFolderLookupMeasurementTest.kt](../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderLookupMeasurementTest.kt): подтверждает 1 поиск корня и 1 поиск группы на обмен с отправкой, 1 поиск корня и 1 поиск группы без отправки.
   - Обновлены ожидания повторного поиска корня в [GoogleDriveTest.kt](../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveTest.kt) (сохранено тестирование конкурентного создания и выбора старейшей папки).
   - Добавлен [DriveFolderCacheTest.kt](../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderCacheTest.kt) (7 тестов): восстановление после 404 при удалении/пересоздании корня и группы (`put`/`list`), восстановление после 403 non-quota и отсутствие сброса при 403 quota, восстановление после 404 на корне при `makeFolder` новой группы, ограничение одним повтором при постоянном 404, выход и повторный вход через `GoogleDriveProvider` (новый поиск и новый аккаунт), смена группы на том же хранилище, параллельный single-flight поиск корня и выбор старейшей групповой папки при конкурентном создании.
4. **Документация:**
   - Точечно обновлён [docs/22-sync-contract.md](../22-sync-contract.md) (поведение кеша папок адаптера Google Drive и восстановление 404/403).
   - [shared-components.md](../agents/shared-components.md) не изменялся: новый общий механизм не вводился.

## Замер до / после

| Сценарий | До (A60-6) | После (DRIVE-ROOT-CACHE) | Тест |
| --- | --- | --- | --- |
| Обмен Google Drive с отправкой пакета (`inspect → put → inspect`) | 5 поисков `plasmaRoot`, 3 поиска `plasmaGroup` | **1** поиск `plasmaRoot`, **1** поиск `plasmaGroup` | `DriveFolderLookupMeasurementTest.oneExchangeWithAPacketUploadRepeatsTheRootFolderLookup` |
| Обмен Google Drive без отправки пакета (`inspect`) | 2 поиска `plasmaRoot`, 1 поиск `plasmaGroup` | **1** поиск `plasmaRoot`, **1** поиск `plasmaGroup` | `DriveFolderLookupMeasurementTest.anExchangeWithoutAnUploadListsEachNamespaceOnce` |

## Что проверено

Все прогоны выполнены 2026-12-16 на локальной JVM (эмулятор и физические ТВ не использовались).

- **Целевые юнит-тесты:**
  `./gradlew :providers:sync:google-drive:test --tests '*GoogleDriveTest*' --tests '*DriveFolderLookupMeasurementTest*' --tests '*DriveFolderCacheTest*' --tests '*DriveB2FolderTest*' --rerun-tasks`
  - Код выхода: `0` (`BUILD SUCCESSFUL`), время: `9s` (15 тестов, 0 failures).
- **Мутационная проверка (убран сброс по 404 / `BOOTSTRAP_REQUIRED` в `isStaleFolderFailure`):**
  `./gradlew :providers:sync:google-drive:test --tests '*DriveFolderCacheTest*' --rerun-tasks`
  - Код выхода: `1` (`BUILD FAILED`), время: `9s`. Упали 3 из 7 тестов: `deletedAndRecreatedFolderRecoversFrom404WithOneRetry`, `staleRootDuringGroupFolderCreationRecoversInOneRetry`, `persistent404RetriesOnlyOnceAndReportsError`. Мутация немедленно откатана.
- **Полный прогон проверки задачи (в переднем плане):**
  `time ./gradlew :providers:sync:google-drive:test :core:sync:test :app-tv:testDebugUnitTest :app-tv:lintDebug`
  - Код выхода: `0` (`BUILD SUCCESSFUL`), время: `13m24.447s` (153 задачи: 78 executed, 64 from cache, 11 up-to-date).
  - Сводка XML:
    - `:providers:sync:google-drive:test`: 101 тест, 0 failures, 0 errors, 1 skipped (live-тест без внешних ключей).
    - `:core:sync:test`: 59 тестов, 0 failures, 0 errors.
    - `:app-tv:testDebugUnitTest`: 1303 теста, 0 failures, 0 errors.
    - `:app-tv:lintDebug`: прошёл без ошибок.

## Что НЕ проверено

- Живой Google Drive API (реальные OAuth client ID и аккаунты не использовались по условию задачи).
- Эмулятор `tv34` и физические ТВ не запускались (UI не менялся; аппаратные пункты → A02, не проверено).

## Версии инструментов и зависимостей

- JDK: OpenJDK `21.0.13.1` (2026-11-17)
- Gradle: `9.9.1`
- Kotlin: `2.4.21`
- Зависимости проекта: [gradle/libs.versions.toml](../../gradle/libs.versions.toml)

## Риски и оставшиеся вопросы

- Если Google Drive на `list()` для удалённой папки вернёт пустой список `200 {"files":[]}` вместо 404, кеш сбросится при ближайшей операции записи (`put`/`makeFolder`), которая вернёт 404, и восстановится в один повтор.
- При ошибке 401 на закешированной папке `callBytes` уже обрабатывает обновление токена; при фатальном отзыве `DeviceAuthSession` помечает grant как `reauthRequired`, поэтому одиночный повтор немедленно завершается `SyncError.AUTHORIZATION` без лишнего сетевого запроса.
- Открытых вопросов нет.

## Изменённые файлы

- [providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDrive.kt](../../providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDrive.kt)
- [providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderLookupMeasurementTest.kt](../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderLookupMeasurementTest.kt)
- [providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderCacheTest.kt](../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderCacheTest.kt) (новый)
- [providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveTest.kt](../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveTest.kt)
- [docs/22-sync-contract.md](../22-sync-contract.md)
- [docs/reviews/DRIVE-ROOT-CACHE.md](DRIVE-ROOT-CACHE.md) (этот отчёт)
