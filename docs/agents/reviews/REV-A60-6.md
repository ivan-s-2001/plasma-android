# REV-A60-6 — ревью повторов на границах (телефон, TorrServer settings, Plasma devices)

- **Дата:** 2026-12-15
- **Ветка:** `q-a60-6` (`c1f451a1`, база `main` `9f68a89d`)
- **Контракт:** [A60-AUDIT.md](../reports/A60-AUDIT.md#план-миграции) (шаг 6), отчёт автора [A60-6.md](../reports/A60-6.md)

## 1. Вердикт

**`fix` (merge после правок):** закрыть P1-гонку чтение↔запись в `FreshReadCache.getOrLoad` (устаревшее чтение, начатое до `invalidate`/`clear`, перезаписывает кеш свежим 5-секундным окном после мутации).

## 2. Критерии приёмки

| Пункт контракта | Статус | Файл:строка |
| --- | --- | --- |
| Single-flight инспекции `releases.files`: общий полёт, отмена при уходе последнего ожидающего, ошибка всем, без утечки в карте | Выполнено | [InspectionFlights.kt:21-54](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/InspectionFlights.kt#L21-L54) |
| Привязка инспекции к актуальному engine/locator (смена сервера посреди полёта не отдаёт старый результат; откат при `infoHash == null`) | Выполнено (не покрыто JVM-тестом, см. F3) | [RemoteBackendImpl.kt:49-55](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L49-L55), [RemoteBackendImpl.kt:448-474](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L448-L474) |
| Повторная валидация перед play сохранена (play не присоединяется к `inspectionFlights`) | Выполнено | [RemoteBackendImpl.kt:504-528](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L504-L528), [RemoteBackendImpl.kt:576-577](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L576-L577) |
| `FreshReadCache` 5 с: инвалидация после записи/сброса/отзыва и при смене цели/аккаунта, без окна старого значения после записи (гонка чтение↔запись) | **Нет (F1)** | [FreshReadCache.kt:23-39](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/FreshReadCache.kt#L23-L39), [TorrServerSettingsViewModel.kt:117-237](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt#L117-L237), [PlasmaSyncController.kt:96-200](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt#L96-L200) |
| Устройство Plasma, отозванное на другом ТВ, не висит дольше 5 с из-за кеша (допустимость) | Выполнено (допустимо по контракту: короткая свежесть 5 с; при отзыве текущего ТВ `authenticatedAddress()` становится `null` после 401 и обходит кеш) | [PlasmaSyncController.kt:179-183](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt#L179-L183), [PlasmaSyncProvider.kt:53-82](../../../providers/sync/plasma-sync/src/main/kotlin/app/plasmatv/providers/sync/plasmasync/PlasmaSyncProvider.kt#L53-L82) |
| Google Drive: код синхронизации не изменён, только честный замер на транспорте | Выполнено | [DriveFolderLookupMeasurementTest.kt:24-85](../../../providers/sync/google-drive/src/test/kotlin/app/plasmatv/providers/sync/googledrive/DriveFolderLookupMeasurementTest.kt#L24-L85) |
| Замеры честные (счётчики на транспорте) и мутации ломают тесты | Частично (F3: wiring `RemoteBackendImpl.inspectRelease` не покрыт JVM-тестами) | [ReleaseInspectionMeasurementTest.kt:45-65](../../../app-tv/src/test/kotlin/app/plasmatv/tv/remote/ReleaseInspectionMeasurementTest.kt#L45-L65), [TorrServerSettingsViewModelTest.kt:842-912](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModelTest.kt#L842-L912), [PlasmaSyncControllerTest.kt:312-340](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncControllerTest.kt#L312-L340) |

## 3. Находки

### F1 | P1 | ВЕРОЯТНО | [FreshReadCache.kt:23-39](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/FreshReadCache.kt#L23-L39)
- **Сценарий → результат:** в `FreshReadCache.getOrLoad(key) { load() }` при промахе выполняется `val value = load()`, после чего безусловно записывается `entries[key] = Entry(value, now())` без проверки, происходили ли `invalidate(key)` или `clear()` пока `load()` висел в сети.
  1. `PlasmaSyncController`: `devices()` (строка 179) и `revoke()` (строка 195) не держат `lock` (`Mutex`), а `login()`/`signOut()` держат `lock`, но не блокируют `devices()`. Если `devices()` получил старый список `[tv1, tv2]` до завершения `revoke("tv2")` → `devicesCache.invalidate(address)` (или до `signOut()`/`login()` → `devicesCache.clear()`), а запись в кеш выполнилась после инвалидации, устаревший список сохраняется в кеш со свежей меткой на 5 с, и следующее чтение `devices()` возвращает уже отозванное устройство (или снимок прошлой сессии).
  2. `TorrServerSettingsViewModel`: `reload()` (строка 132, вызывается из `TorrServerParamsPage` через `LaunchedEffect(Unit)` при повторном открытии страницы, пока `ViewModel` жив) не отменяет `operationJob`, а `resetToDefaults()` (строка 226) не отменяет `loadJob`. Если `reload()` читает старые настройки параллельно с `save()`/`resetToDefaults()`, а `load()` завершается после `readCache?.invalidate(target)` (строки 188, 237), `FreshReadCache` записывает старую модель на новые 5 с, и повторный `reload()` возвращает старое значение.
- **Свидетельство:** [FreshReadCache.kt:23-39](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/FreshReadCache.kt#L23-L39) — отсутствует счётчик эпохи/поколения инвалидации между началом и завершением `load()`.
- **Что исправить:** в `FreshReadCache` фиксировать поколение (монотонный счётчик, увеличиваемый в `invalidate` и `clear`) до вызова `load()` и не записывать результат в `entries`, если поколение изменилось за время `load()`; добавить детерминированный юнит-тест в `FreshReadCacheTest`, воспроизводящий перекрытие `getOrLoad` ↔ `invalidate`/`clear`.

### F2 | P2 | ВЕРОЯТНО | [TorrServerSettingsViewModel.kt:110-117](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt#L110-L117)
- **Сценарий → результат:** в `TorrServerSettingsViewModel.init` поле `target` инициализируется как `null`. При первом получении цели из `targets.collect` условие `next == target` ложно (`TargetA != null`), поэтому на каждом создании `ViewModel` вызывается `readCache?.clear()`. При выходе из раздела «Настройки» (уничтожении `ViewModel`) и повторном входе в «Параметры TorrServer» в пределах 5 с общий кеш [AppContainer.kt:498](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L498) очищается до первого `reload()`, и запрос уходит на сервер повторно.
- **Свидетельство:** [TorrServerSettingsViewModel.kt:85](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt#L85), [TorrServerSettingsViewModel.kt:110-117](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt#L110-L117).
- **Что исправить:** вызывать `readCache?.clear()` только при реальной смене цели (когда предыдущее `target != null`), а не при первичной инициализации `ViewModel`.

### F3 | P2 | ПОДТВЕРЖДЕНО | [RemoteBackendImpl.kt:448-474](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L448-L474)
- **Сценарий → результат:** привязка `RemoteBackendImpl.inspectRelease` к `InspectionFlights`, построение `InspectionKey` (включая `engineToken()`) и откат при `infoHash == null` не покрыты ни одним JVM-тестом: `InspectionFlightsTest` и `ReleaseInspectionMeasurementTest` тестируют `InspectionFlights` напрямую.
- **Свидетельство:** мутация M6 (полный обход `inspectionFlights.await(...)` в `RemoteBackendImpl.inspectRelease`) выжила — `./gradlew :app-tv:testDebugUnitTest --tests '*Remote*' --tests '*Inspection*'` завершился с `exit 0` (`BUILD SUCCESSFUL`).
- **Что исправить:** вынести логику ключа/отката (по аналогии с `collectPhoneStats` в [RemoteBackendImpl.kt:658](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L658)) или покрыть её JVM-тестом, проверяющим разделение ключей при смене engine и откат при `infoHash == null`.

## 4. Прогоны

| Команда | Код выхода | Время | Ключевой вывод |
| --- | --- | --- | --- |
| `time ./gradlew :remote:server:test :app-tv:testDebugUnitTest :engine:torrserver:test :providers:sync:google-drive:test --tests '*DriveFolderLookupMeasurementTest*'` | `0` | `10.064s` | `BUILD SUCCESSFUL in 9s` (часть задач из кеша) |
| `time ./gradlew :remote:server:test --rerun :app-tv:testDebugUnitTest --rerun :engine:torrserver:test --rerun :providers:sync:google-drive:test --tests '*DriveFolderLookupMeasurementTest*' --rerun` | `0` | `1m3.347s` | `BUILD SUCCESSFUL in 1m 2s`, все 4 тестовых задачи выполнены заново |
| Проверка 28 относительных ссылок в `docs/agents/reports/A60-6.md` (`python3 -c`) | `0` | `<1s` | `Checked 28 links, missing: []` |

## 5. Мутации

Все мутации откатывались немедленно через `git checkout -- <файл>`; итоговый `git status` чистый.

| # | Файл:строка | Мутация | Команда | Результат |
| --- | --- | --- | --- | --- |
| M1 | `InspectionFlights.kt:32` | `val existing: Flight? = null` (отключить присоединение к активному полёту) | `:app-tv:testDebugUnitTest --tests '*InspectionFlightsTest*' --tests '*ReleaseInspectionMeasurementTest*'` | Убита (`exit 1`): упали 4 теста (`parallelIdenticalInspectionsShareOneLoad`, `errorReachesEveryWaiter`, `lastWaiterLeavingCancelsTheLoad`, `twoTabsOpeningTheSameReleaseInspectOnce`) |
| M2 | `InspectionFlights.kt:52` | `if (false && cancel)` (не отменять полёт при уходе последнего ожидающего) | `:app-tv:testDebugUnitTest --tests '*InspectionFlightsTest*'` | Убита (`exit 1`): упал `lastWaiterLeavingCancelsTheLoad` |
| M3 | `FreshReadCache.kt:24` | `false && now() - it.atMs < windowMs` (отключить окно свежести) | `:app-tv:testDebugUnitTest --tests '*FreshReadCacheTest*' --tests '*TorrServerSettingsViewModelTest*' --tests '*PlasmaSyncControllerTest*'` | Убита (`exit 1`): упали 3 теста (`backToBackReadsShareOneLoad`, `back-to-back device listings read once`, `back-to-back reloads within the freshness window read once`) |
| M4 | `TorrServerSettingsViewModel.kt:188,237` | Закомментировать `readCache?.invalidate(target)` после `save` и `resetToDefaults` | `:app-tv:testDebugUnitTest --tests '*TorrServerSettingsViewModelTest*'` | Убита (`exit 1`): упали 2 теста (`a save invalidates the cache...`, `a reset invalidates the cache...`) |
| M5 | `PlasmaSyncController.kt:199` | Закомментировать `devicesCache.invalidate(address)` после `revoke` | `:app-tv:testDebugUnitTest --tests '*PlasmaSyncControllerTest*'` | Убита (`exit 1`): упал `revoking a device invalidates the cached listing` |
| M6 | `RemoteBackendImpl.kt:448-454` | Убрать `inspectionFlights.await(...)` в `inspectRelease` | `:app-tv:testDebugUnitTest --tests '*Remote*' --tests '*Inspection*'` | **ВЫЖИЛА** (`exit 0`, см. F3) |
| M7 | `TorrServerSettingsViewModel.kt:117` | Закомментировать `readCache?.clear()` при смене цели | `:app-tv:testDebugUnitTest --tests '*TorrServerSettingsViewModelTest*'` | **ВЫЖИЛА** (`exit 0`; ключ `TorrServerTarget` сам изолирует `A → B`, тест не проверяет возврат `A → B → A`) |

## 6. Визуальная проверка

Не применимо: UI, Compose-экраны и макеты не изменялись.

## 7. Честность отчёта автора

| Заявление в `A60-6.md` | Факт |
| --- | --- |
| Код синхронизации Google Drive не изменялся, только тест-замер | Подтверждено `git diff --stat main...HEAD`: в `core/sync/` и `providers/sync/` добавлен только `DriveFolderLookupMeasurementTest.kt`. |
| Замер Google Drive: 5 поисков `plasmaRoot` с отправкой пакета, 2 без отправки | Подтверждено по коду `GoogleDriveStorage.kt:91-106`, `ObjectDataset.kt:58-96` и прогону `DriveFolderLookupMeasurementTest`. |
| Замеры п.1 и п.2 считают обращения на транспорте | Подтверждено: `MockWebServer` в `ReleaseInspectionMeasurementTest`, `TorrServerSettingsViewModelTest`, `PlasmaSyncControllerTest`; OkHttp-интерсептор в `DriveFolderLookupMeasurementTest`. |
| «мутация (запись/отзыв/смена цели) инвалидирует кеш, поэтому устаревший снимок не показывается после изменения» (`A60-6.md:126`) | **Расхождение:** верно только для последовательных операций; при перекрывающихся `getOrLoad` и `invalidate`/`clear` устаревший снимок записывается в кеш на 5 с (F1). |

## 8. Вопросы и вне объёма

- **Вопросы:** нет.
- **Вне объёма:** в `TorrServerSettingsViewModel.kt` `reload()` не отменяет `operationJob`, а `resetToDefaults()` не отменяет `loadJob` — существовало до A60-6, но влияет на достижимость F1; исправление F1 в `FreshReadCache` закрывает окно кеша независимо от вызывающих.

## 9. Что не проверено

- Эмулятор (`tv34`), `androidTest` (`RemoteBridgeProbe`) и физические ТВ (`<адрес ТВ>`, `<адрес ТВ>`) не запускались (не требовалось заданием; аппаратные пункты → A02, не проверено).
- Реальные Google Drive, TorrServer и Plasma Sync не использовались.
