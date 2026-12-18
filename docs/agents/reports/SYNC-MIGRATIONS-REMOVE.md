# SYNC-MIGRATIONS-REMOVE · A10

2026-12-16. Основание — [решение 2026-12-16](../../11-decisions.md#решения) и [аудит](SYNC-MIGRATIONS-AUDIT.md). Ветка `sync-mig-remove`. Продолжение работы Codex (его правки пакета 1 проверены и доведены).

## Что удалено (коммиты)

| Пакет | Коммит | Удалено |
| --- | --- | --- |
| 1. Старый файловый транспорт | `38212d53` | `ObjectDataset.kt` (300 строк), три провайдера больше не создают транспорт v2/v3; в `CloudFolderDestination` — `legacy`, `headOrNull`, миграция старой группы (`SyncRoutePort.migrateCloud`), чтение старых блоков/пакетов; в планировщике — повтор после сохранённого `BOOTSTRAP_REQUIRED`/`GENERATION_CONFLICT`. `OBJECT_ID` вынесен в `ObjectStorage.kt`. Тесты: удалены `DifferentGroupDescendantTest`, `DriveJournalReadTest`, `DriveDatasetTest`, `LegacyReliabilityCalibrationTest`, 3 сценария upgrade в `ReviewB2RelogProbeTest`, `anExistingLinkMigrates…` в OneDrive; из `DriveCloudCapTest` и `DriveRepublishMigrationTest` убраны сценарии журнала пакетов, компакции, чтения форматов 2/3, конкурентной головы манифестов (7 + 3 теста). Сценарии переключения набора (`DatasetSwitchTest`, `SecondTvDatasetSwitchTest`, `EmptyTvConnectTest`, остаток `DriveCloudCapTest`/`DriveRepublishMigrationTest`) переведены на B2 (`B2Drive`). |
| 2. `binding`/legacy в ядре, класс C | `efd50930` | Запись маркера `binding`, `legacy` в `bind/remember/attachDestination`, возврат `Boolean` из `relink`. Поле `binding` в `Link` **оставлено только для чтения** (ссылки v9 на ТВ его содержат, `syncJson` строгий). Запасные ключи состояния писателя B2 (`SyncCore`). Формат 1 токена Google (`GoogleTokenVault`) — теперь `STORAGE`. |
| 3. DataStore/endpoint | `b3a2e400` | `prepareLocalData` в обоих контроллерах и `AppContainer`; `SharedData.migrateOnce`, импорты `items.v1`, `settings.v1`, `settings.addresses.v1`; `SearchEndpointsMigration`; конвертер `migrateSearchServers`/`legacyServerId`/`LEGACY_SEARCH_ADDRESSES`, `transferLegacySearchSecrets`; копия DEVICE `ui.recentSearches`. Тесты: `SearchEndpointsMigrationTest` удалён, из `SearchServerMigrationTest` (→ `SearchServerSharedSettingsTest`) оставлены круговой обмен записи и opaque replay. |
| 4. Room | `13b0a8ce` | БД **v10**. `AutoMigration` 1→…→6, 8→9, `ProfileMigration`, `SyncStateMigration`; сущности `OutboxEntity`, `SyncVersionEntity`, `DeviceCounter`, DAO журнала Lamport, `history.SyncLog`. Константы полей вынесены в `SyncField`. `Migration(9, 10)` удаляет только `sync_outbox`, `sync_version`. `fallbackToDestructiveMigrationFrom(true, 1..8)`; общего fallback и downgrade нет. Схемы 1–8 удалены, добавлена `10.json`, `9.json` оставлена. |
| 5. Документы | последний коммит | `14-sync`, `22-sync-contract`, `28-sync-provider-api`, `33-onedrive-oauth`: убраны описания переходов, добавлена строка про минимум v9. |

## Оставлено и почему

- **Класс B** не тронут (карантин блоков, смена набора, `RoomSyncEventLog.attach`: тот же код питает восстановление после карантина).
- **Класс C, оставлено сознательно:** допрофильный алиас адресов (`Protocol.logical`, `SyncCore.version`, `SharedSyncStore`, `legacyProfile()`, `ProfileRepository.initialize`) — живой путь восстановления и чтения чужих событий, удаление меняет трактовку облачных данных (запрет «не менять формат облака»); срок удержания позиции `?: event.changed` (`Protocol.kt`) — однострочный безопасный умолчатель; фильтр `DeliveryScope.STORAGE` в `SyncRuntime`; адаптер редактора `legacyEndpoints/updateLegacyEditors` — это текущий UI ввода ключа, не миграция. Нужно решение владельца, если их тоже снимать.
- `binding` в `Link` — поле для чтения, пока на ТВ есть ссылки, записанные до 2026-12-16.
- Облачные объекты v2/v3 не удалялись (Q3).

## Отступления от задания

- Тест 9→10 и сброс v8 сделаны как probe в стиле проекта (`HistoryProbe -e phase migration`, база строится из точного SQL `9.json`), а не `MigrationTestHelper`: `room-testing` и `androidx.test` в проекте нет, новая зависимость не согласована.
- Поведение B2, замеченное при переводе тестов (не изменялось): при подтверждении облака объект набора читается дважды; смена набора на файловом облаке всегда даёт новый UUID группы (документ 22 исправлен); `discardStaged` оставляет сироты-объекты.
- Класс-A тест `SyncCoreProbe.migrateOversizedState` и шаги миграции в `ProfilesProbe`/`HistoryProbe.fileBinding` убраны (v5/v6/v7 больше не открываются).

## Проверка

- JVM по модулям провайдеров и ядра: `./gradlew --no-daemon :core:sync:test :providers:sync:{google-drive,onedrive,yandex-disk,object-store,plasma-sync,cursor-test}:test --continue` — после правок все зелёные; единственное падение прогона (`YandexEndpointsTest`) исправлено (ожидаемые запросы без старого списка) и пройдено.
- Итог: `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug --continue` — **exit 0** (BUILD SUCCESSFUL, 2026-12-16). До этого `app-tv:testDebugUnitTest` падал в 3 тестах `CloudSignInFlowTest` (сид не сохранял связь) — исправлено коммитом `test(sync): persist the seed link…`.
- Эмулятор `tv34` (был свободен, закрыт после): `adb shell am instrument -w -e phase migration app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe` → PASS: v9 с историей, профилем, ручными сопоставлениями, meta, chunks, drafts, events (неотправленное), receipt, route head → всё на месте, таблиц Lamport нет; v8 создаётся заново без падения.
- Мутации (HistoryProbe `migration`): убрать `fallbackToDestructiveMigrationFrom` → `IllegalStateException: A migration from 8 to 10 was required but not found`; добавить в `Migration(9,10)` `DELETE FROM sync_receipts` → `Check failed`. Обе пойманы, откачены.

## Не проверено

- Установка сборки с `main` (v9) и затем этой сборки поверх на `tv34` (данные синхронизации, обмен B2): не выполнялась — сборка `main` не готовилась; покрыто только probe 9→10 на файле, собранном из `9.json`.
- Реальные облака, аппаратные ТВ → A02, не проверено. ТВ владельца не трогались.
- Удаление класса C из списка «оставлено» — не сделано (см. выше).

## Риски

- Снятие запасных ключей писателя B2: ТВ с ранними dev-вариантами B2 теряют верхнюю резервацию номера; при коллизии имени загрузка даст `ObjectWriteConflict` (громко), не тихую порчу.
- Google grant формата 1 теперь читается как ошибка хранилища (раньше — запрос повторного входа).
- Сборки по commit-ам 1–3 отдельно не прогонялись полным набором: тесты запускались на объединённом дереве; финальный прогон — на последнем коммите.

Инструменты: Gradle (wrapper проекта), JDK 21, Room 2.8.5, Kotlin 2.4.21.
