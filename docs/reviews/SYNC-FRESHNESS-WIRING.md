# SYNC-FRESHNESS-WIRING (часть 2): свежесть данных при фоновом обмене — проводка на экраны

> **Дата:** 2026-12-16 · **Ветка:** `fresh-wiring` · **Задача:** оркестрация `task_3a38e4a9536f` / `ctx_4f4c250cf07d`
> **Основание:** решение владельца 2026-12-16 ([11-decisions.md](../11-decisions.md)), ДС §7.8 ([18-design-system.md](../design/18-design-system.md)),
> макеты `sync-indicator-home.html` / `sync-indicator-catalog.html`, исследование [startup-sync-freshness-2026-12.md](../research/startup-sync-freshness-2026-12.md) §5.2 и §7.
> **Часть 1** влита ранее: `5f384c17` (`SyncFreshnessTracker`, индикатор в rail, общий `FocusHeld`, `SyncAwareSection`).

## Что сделано

Только механизмы части 1 — никаких своих флагов и задержек на экранах.

1. **Щель 1 — 10-минутная ловушка рекомендаций.** `RecommendationsRepository.evaluate()`
   ([RecommendationsRepository.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt)):
   первый пересчёт процесса (`lastRunMs == 0`) ждёт конца «догоняем» (`catchingUp.first { !it }`) —
   **вариант 2 §5.2**. Обоснование выбора: вариант 1 (сокращать интервал после смены истории) оставлял
   двойную работу — пересчёт на устаревшей истории успевал стартовать, и свежая история из облака
   попадала в `MIN_INTERVAL_MS` уже после него; вариант 2 выполняет пересчёт один раз, уже по свежей
   истории. Ожидание завершается всегда: `SyncFreshnessTracker` переводит «догоняем» в `Fresh`/`Failed`
   по успеху/ошибке любого включённого маршрута (плюс stall-дедлайн части 1), отдельного таймаута обмена нет.
   `AppContainer` связывает `freshness.state` → `catchingUp` репозитория.
2. **Подпись `seen`** — `inputs.seen.hashCode()` вместо `inputs.seen.size` (§5.2 п.3): замена одного тайтла
   другим при том же размере меняет подпись, устаревший пул не скрывает новый тайтл и не показывает снятый.
3. **Щель 2 — «заморозка» рекомендаций на главной.** `HomeScreen`: фильтр `if (!focusLanded)` убран —
   новый расчёт применяется всегда. Политика по таблице §7 исследования — новый `HomeRowHold`
   ([HomeRowHold.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeRowHold.kt)) поверх `FocusHeld`:
   состав под фокусом ждёт ухода фокуса; появление/опустение ряда на месте фокуса или ниже откладывается
   (вставка там сдвигает строки под курсором) и приземляется при `approach` на место ряда/выше или при уходе
   фокуса; прогресс/статус и всё вне фокуса — сразу. `replacesShownCards` извлечена в общий `HomeRows.kt`
   и переиспользована `CatalogFeed` (дубли не заводятся). «Рекомендуем вам» во время «догоняем» обёрнут
   `SyncAwareSection` (блок фиксированной высоты, не фокусируется, ряды ниже не прыгают).
4. **Щель 3 — каталог «Для вас».** `CatalogBrowseSource.catchingUp` (дефолт `flowOf(false)` — старые фейки не ломаются),
   `ContainerBrowseSource` берёт его из `freshness`. Во время обмена при сортировке «Для вас»: первая страница —
   популярная часть без устаревшей личной (`ForYouPart(emptyList(), null)`), над сеткой блок
   `SyncAwareSection` (`sync_section_caption_catalog`), раздел **не переключается** автоматически (решение
   владельца). После обмена тот же раздел пересобирается по свежей истории (`apply(f)`), `focusedId` сохраняется,
   разделитель «Дальше — популярное» возвращается вместе с личной частью.
5. **Щель 4 — реактивный «Продолжить» на карточке.** `WatchHistory.observeLatestFor(media)` поверх существующего
   `HistoryDao.observeAllProgress` (сортировка `updated_at_ms DESC`), предикат тот же, что у `latestFor`
   (`entity_key = медиа` или `LIKE 'медиа/%'`) — новая DAO-выборка не заведена. `DetailsViewModel` подписан на
   поток (`lastViewingFlow`), RESUMED-коллектор `refreshLastViewing()` в `DetailsScreen` удалён.
   `SourcesViewModel` (однократное чтение при старте воспроизведения) не тронут — там это корректно.
6. **Щель 5 — избранное/история.** Проверено: оба экрана уже реактивны (`observeHistory`/`entriesFor` →
   `collectAsState`); обмен, пришедший в Room, обновляет списки сам. `FocusHeld` не нужен: это один список/сетка,
   фокус держится по ключам карточек, вставки над фокусом нет (ряды не переставляются). Зафиксировано здесь, кода нет.

## Тесты (красные до фикса, мутации ловятся)

| Файл | Ловит мутацию |
| --- | --- |
| `RecommendationsCatchUpTest` | без ожидания «догоняем» (тест 1); подпись по размеру `seen` (тест 4) |
| `CatalogCatchUpTest` | без пересборки страниц после обмена; автопереключение раздела |
| `HomeRowHoldTest` | без откладки появления/опустения; без публикации при `approach`; инверсия сравнения мест |
| `LatestForTest` | предикат реактивного «Продолжить» расходится с `latestFor` |
| `DetailsReactiveLastTest` | без подписки на поток (однократное чтение) |
| `HomeFreshnessWiringTest` | возврат фильтра `focusLanded`; проводка `SyncAwareSection`/`catchingUp` |

Мутации прогнаны в обе стороны: удаление ожидания в `evaluate` → 1 падение; `seen.size` в подписи → 1 падение;
возврат фильтра фокуса в `HomeScreen` → 1 падение; удаление пересборки каталога → 1 падение; удаление подписки
`DetailsViewModel` → 1 падение. Все восстановлены, полный прогон зелёный.

## Проверки

- `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug` — **BUILD SUCCESSFUL, exit 0**, 2026-12-16 (~17:52, 1 м 34 с; повторный прогон 16:59 — UP-TO-DATE, exit 0).
- Целевой прогон новых/затронутых классов (29 тестов) — exit 0, 2026-12-16.
- `./gradlew :app-tv:assembleDebug` — exit 0, 2026-12-16 16:56 (включая frozen-сборку веб-каркаса).
- **Эмулятор `tv34`** (свободен, `adb devices` пуст до запуска): APK установлен, приложение запущено
  (`Displayed ... MainActivity +559 мс`), скриншоты главной и каталога сняты (`/tmp/opencode/tv34-home.png`,
  `tv34-catalog.png`), FATAL/AndroidRuntime в logcat нет; эмулятор остановлен (`adb emu kill`, `adb devices` пуст).
  **Состояние «Догоняем» на эмуляторе не воспроизведено**: провайдеры синхронизации требуют внешних секретов
  (нет в репозитории), без включённых маршрутов `SyncFreshness` = `Fresh` и блок не показывается — это
  корректное поведение, но сравнение с макетами ±4 dp в этом прогоне не выполнено → «не проверено» ниже.

## Не проверено

- Блок `SyncAwareSection` и индикатор в состоянии «Догоняем» на эмуляторе против макетов (`sync-indicator-home.html`,
  `sync-indicator-catalog.html`) — нужны внешние ключи провайдеров; → не проверено.
- Читаемость с дивана, HDR/DV/AFR, декодирование — → A02, не проверено (аппаратный прогон один, этап R1.HW).
- Live-команды (`*Live*`) без переменных окружения — пропущены (значения выдаются извне).

## Версии

JDK 21, Gradle 9.9.1, Android SDK `platforms;android-37.0`, движок AAR `v0.1.9-plasma.1` (GitHub Release форка),
pnpm 12.5.1 / Node 24.15.0 (веб-каркас внутри сборки).

## Риски и оставшиеся вопросы

- Восстановление фокуса сетки каталога после пересборки страниц (`MediaGrid` восстанавливает `focusedId` только
  при первом входе): если тайтл под фокусом не попал в новую личную часть, фокус встанет на ближайший —
  смена состава под фокусом здесь ограничена самим обменом (редко), принято как компромисс; зафиксировано для ревью.
- `HomeRowHold.place()` — логическое место, а не индекс вёрстки: крайний случай «ряд выше фокуса с равным местом»
  (отложенная «Продолжить» + фокус в «Рекомендуем вам») приземляется при подходе фокуса — вставка совпадает с
  движением фокуса вверх; принято, покрыто тестом 5 таблицы §7.
- `SyncAwareSection` на главной имеет фиксированную высоту 130 dp (токен `SyncAwareBlock`) — отличная от высоты
  ряда; согласовано макетом владельца, ряды ниже не прыгают внутри блока.

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt` (ожидание «догоняем», подпись `seen`, конструкторы)
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt` (связка `catchingUp`)
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/history/WatchHistory.kt` (`observeLatestFor`, `latestForOf`)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt` (`HomeViewModel`: `HomeRowHold`, `catchingUp`, `approach`; `DetailsViewModel`: реактивный `lastViewingFlow`)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt` (убран фильтр фокуса, `SyncAwareSection` ряда)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeRowHold.kt` (новый), `HomeRows.kt` (`replacesShownCards`), `CatalogFeed.kt` (переиспользование)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/BrowseViewModels.kt`, `BrowseScreens.kt` (щель 3)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/DetailsScreen.kt` (убран RESUMED-коллектор)
- `app-tv/src/main/res/values/strings.xml`, `values-en/strings.xml` (подписи причин обновления)
- `docs/agents/shared-components.md` (реестр: `HomeRowHold`, уточнения `FocusHeld`/`SyncAwareSection`)
- Тесты: `RecommendationsCatchUpTest`, `CatalogCatchUpTest`, `HomeRowHoldTest`, `LatestForTest`, `DetailsReactiveLastTest`, `HomeFreshnessWiringTest`