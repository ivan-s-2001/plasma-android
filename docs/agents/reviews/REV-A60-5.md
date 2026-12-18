# REV-A60-5 — ревью общих загрузок рекомендаций и Airing

- **Дата:** 2026-12-15
- **Ветка:** `a60-5-shared-recommendations` (HEAD `2625e75b`), ревью в `review-a60-5-shared`
- **Задание:** [A60-AUDIT.md](../reports/A60-AUDIT.md) шаг 5; отчёт автора [A60-5.md](../reports/A60-5.md)

## 1. Вердикт

**fix** — один P1: взаимная блокировка фонового шлюза `CachingCatalogProvider` (подтверждена пробой). Остальное: P2/P3 записаны, merge после исправления F1.

## 2. Критерии приёмки

| Пункт | Статус | Где |
| --- | --- | --- |
| 1. Поздний ответ старого поколения/языка не пишется в Room (Airing, рекомендации) | выполнено (с оговорками F2, F3) | `SeriesAiringCache.kt:57-72`, `RecoCalculator.kt:67-70,94`, `RecommendationsRepository.kt:252-272` |
| 2. Watch Next: сбой ≠ «нет новых серий» | выполнено | `AppContainer.kt:279` (`allowStale = false`, сбой бросается), `WatchNextUpdates.kt:81,120` (`preserve` для не загрузившихся) |
| 3. Фон (лимит 2) не вытесняет/не задерживает первый экран | выполнено для LRU и приоритета; **нет** по отсутствию дедлока | `CachingCatalogProvider.kt:putEntryLocked`, шлюз в `acquirePendingLocked`; F1 |
| 3b. Отмена фона при смене профиля/конфигурации | частично: `invalidateAll()` отменяет pending, но фон-читатели без `ReleaseWhenUnused` держат `keep=true` | F1 |
| 4. Замер 18→10 и 16→10 честный | выполнено | счётчик — `Interceptor` OkHttp (`SharedCatalogFetchBenchmarkTest.kt:CountingTmdbTransport`), не кеш; сценарий синтетический (2 фильма, 2 сериала) |
| 5. Мутации ломают тесты | в основном (5 из 6), один выживший мутант F4 | раздел 5 |

## 3. Находки

### F1 — P1 | ПОДТВЕРЖДЕНО | `CachingCatalogProvider.kt` (`acquirePendingLocked`, `runBackground`; шлюз `backgroundActive < maxBackgroundConcurrency`)

**Сценарий.** Два фоновых `details(movie)` (например Watch Next `loadDescription` + рекомендации `genresOf`) одной франшизы занимают оба разрешения (лимит 2) и идут в `loadDetails` → `collection(X)`. До этого фоновый вызов `collection(X)` (`CollectionSource.partsOf` из `resolveCollections`) уже создал pending и ждёт разрешения шлюза. Вложенные `collection(X)` двух details присоединяются (`joined`) к этому ожидающему pending, а он ждёт разрешения, которое держат они сами → **взаимная блокировка**. Маркер `BackgroundPermitHeld` защищает только случай, когда вложенный запрос создаёт pending сам; присоединение к уже ожидающему pending его не обходит.

**Следствие.** Оба разрешения утекают: пока не вызван `invalidateAll()`, все фоновые загрузки (Watch Next, рекомендации, индексация коллекций) стоят. Отмена читателей не помогает: фоновые читатели без `ReleaseWhenUnused` ставят `keep=true`, `releasePending` pending не отменяет. Первый экран не страдает (foreground не ждёт шлюз).

**Steelman автора.** Тест `nested details and collection under background load does not deadlock at concurrency 1` покрывает вложенность; но только случай, когда вложенный pending создаёт сам держатель разрешения.

**Свидетельство.** Проба `core/catalog/src/test/kotlin/app/plasmatv/core/catalog/BackgroundGateDeadlockProbeTest.kt` (коммит «REV-A60-5: probe…», помечен `@Ignore`, чтобы гейт ветки оставался зелёным). Без `@Ignore`: `./gradlew :core:catalog:test --tests '*DeadlockProbe*'` → `AssertionError: details A completed` (FAILED); контрольный вариант без ожидающего `collection(55)` в том же файле проходит.

**Что исправить (критерий).** Ожидающий шлюз pending, к которому присоединился держатель разрешения, не должен блокироваться: например, повышать/освобождать pending от шлюза при присоединении держателя `BackgroundPermitHeld` или не занимать разрешение у запросов, вложенных в уже держащий разрешение. Проба из репозитория должна стать зелёной (снять `@Ignore`).

### F2 — P2 | ВЕРОЯТНО | `SeriesAiringCache.kt:57,59` + `RecommendationsRepository.kt:190-205`

`startedLang`/`startedGen` берутся из `latestLanguage`/`latestConfigKey`, которые обновляет только поток настроек репозитория рекомендаций (`start()`), а загрузка Watch Next идёт с `cfgSettings` собственного потока (`AppContainer.kt:270-280`). Если вызов `get` начался до того, как репозиторий увидел смену языка, а загрузка — уже в новом языке, запись пометится старым языком и пройдёт проверку поколения (ключ ещё не сменился). Окно мало, последствие — одна лишняя перезагрузка при следующем чтении (язык записи ≠ текущему), но не порча. Проверка: тестов на это окно нет. Исправить: брать поколение/язык из тех же `settings`, с которыми идёт загрузка.

### F3 — P2 | ВЕРОЯТНО | `AppContainer.kt:384` (`genresOf` → `noteDetails`)

`genresOf` вызывает `catalog().details(media)` (настройки на момент вызова) и затем `noteDetails(it)` без проверки поколения: поздняя карточка прежнего языка после `known.clear()` (`RecommendationsRepository.kt:203`) снова кладёт жанры старого языка в `known`, и они подмешиваются в расчёт (`snapshot.favoriteGenres + known…`). В Room напрямую не пишется (итог защищён `isCurrentGeneration`), но проекция следующего расчёта может смешать языки жанров. Исправить: отбрасывать `noteDetails`, если язык/поколение изменились с момента вызова.

### F4 — P2 | ПОДТВЕРЖДЕНО (мутант выжил) | `RecommendationsRepository.kt:268,272`

Удаление обеих проверок `if (!isCurrentGeneration()) return false` в `calculate` не ломает ни один тест (`./gradlew :app-tv:testDebugUnitTest --tests '*Reco*' --tests '*LanguageSwitch*'` → `BUILD SUCCESSFUL`). Защита на уровне `RecoCalculator` (последняя проверка перед `Computed`) покрыта, но окно между вычислением и `store.put(RESULT_KEY)`/`_latest.value` в репозитории тестами не проверяется. Нужен тест: смена конфигурации во время `calculator.compute`/после него → `store.put` и `_latest` не меняются.

### F5 — P3 | ВЕРОЯТНО | `SeriesAiringCache.kt:76`

При сбое загрузки возвращается устаревшая запись (`allowStale`) даже другого языка (`fresh()` её отклонил из-за языка, но `cached?.first` используется). Для офлайна допустимо, но ряд «Продолжить просмотр» может показать названия прежнего языка. Решение за владельцем; записано.

## 4. Прогоны

| Команда | Код | Время | Примечание |
| --- | --- | --- | --- |
| `./gradlew :core:catalog:test :app-tv:testDebugUnitTest` (HEAD ветки автора) | 0 | 7 с | `BUILD SUCCESSFUL`, обе задачи `FROM-CACHE` (результат ранее выполненного тождественного прогона). С `--offline` задача `resolveEmbeddedEngineAar` падает (`nuvio-engine v0.1.8-plasma.1 is not cached`), поэтому прогон без `--offline` |
| `./gradlew :core:catalog:test :app-tv:testDebugUnitTest --no-build-cache --rerun` | 0 | 54 с | `:app-tv:testDebugUnitTest` выполнен заново, `BUILD SUCCESSFUL`; `:core:catalog:test` — `UP-TO-DATE` (вход идентичен прогону с мутациями после отката) |
| проба F1 без `@Ignore` | 1 | 1 с | `AssertionError: details A completed`; контроль без `collection` — зелёный |

Эмулятор не запускался (кадр автора принят как есть). Флейк `SwitchWatcherTest`, о котором пишет автор, в моих прогонах не проявился.

## 5. Мутации (все откачены, `git status` чист)

| № | Мутация | Тесты | Результат |
| --- | --- | --- | --- |
| M1 | убрана проверка поколения после `load()` в `SeriesAiringCache.get` | `SeriesAiringCacheTest` | убит (`late response of old config generation is not written to store`) |
| M2 | убраны обе проверки `isCurrentGeneration()` в `RecoCalculator` | `*Reco*`, `*LanguageSwitch*` | убит (2 теста) |
| M2b | убраны обе проверки `isCurrentGeneration()` в `RecommendationsRepository.calculate` | те же | **выжил** (F4) |
| M3 | `putEntryLocked` вытесняет самую старую запись независимо от фона | `:core:catalog:test` | убит (`background loads do not evict foreground entries from LRU`) |
| M4 | убран приоритет `foregroundActive == 0` | `:core:catalog:test` | убит (`background concurrency is bounded and yields to foreground…`) |
| M5 | убрана проверка языка в `SeriesAiringCache.fresh` | `SeriesAiringCacheTest`, `*LanguageSwitch*` | убит (`language change reloads cached airing projection in new language`) |
| M6 | снят лимит `backgroundActive < maxBackgroundConcurrency` | `:core:catalog:test` | убит (тот же тест лимита) |

## 6. Визуальная проверка

Не проводилась (по заданию эмулятор не нужен; кадры автора `A60-5-tv34-*.png` не оценивались как соответствие макету).

## 7. Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| Замер 18→10 (холодный старт), 16→10 (смена языка) через счётчик транспорта | подтверждено по коду: счётчик — OkHttp `Interceptor`; повторный запуск замера не выполнялся, цифры не перепроверены |
| «вложенные вызовы защищены `BackgroundPermitHeld` от самоблокировки» | верно только для случая, когда вложенный запрос создаёт держатель разрешения; присоединение к уже ожидающему pending блокируется (F1) |
| «без дедлока на повышении» | тест покрывает повышение, но не этот сценарий |
| Гейт зелёный | подтверждено (раздел 4) |

## 8. Вне объёма

- `LanguageSwitch` и бенчмарк используют синтетические фикстуры; реальные TMDB/облака не трогались, ТВ не использовались.
