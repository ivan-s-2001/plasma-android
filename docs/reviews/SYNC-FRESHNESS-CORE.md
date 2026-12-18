# SYNC-FRESHNESS-CORE (часть 1): единый механизм свежести и индикатор синхронизации

> **Дата:** 2026-12-16 · **Ветка:** `fresh-core` · **Задача:** оркестрация `task_1c5bf2f21f78` / `ctx_13efb8ea5d57`
> **Основание:** решение владельца 2026-12-16 ([11-decisions.md](../11-decisions.md)), ДС §7.8 ([18-design-system.md](../design/18-design-system.md)), макеты `sync-indicator-*.html`, исследование [startup-sync-freshness-2026-12.md](../research/startup-sync-freshness-2026-12.md) (архив).

## Что сделано

1. **`SyncFreshness` — источник состояния свежести** ([core/sync/.../SyncFreshness.kt](../../core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncFreshness.kt)): чистый класс `SyncFreshnessTracker`, производный от `SyncRuntime.status` / `networkAvailable` / нового `foregroundAt`; без второго планировщика и без таймаутов обмена. Маршрут «включён» при фазе ≠ DISABLED. Армирование «догоняем»: первое появление включённого маршрута (старт процесса), сеть false→true, возврат на передний план после отсутствия ≥ `FOREGROUND_STALE_MS` = 30 мин (порог обоснован: периодический обмен раз в 60 с, пока процесс жив; за 30 мин другой ТВ мог написать новую историю). Оценка: нет маршрутов → Fresh; нет сети → Failed; в окне догоняем: любая ошибка → Failed, все успехи с `lastSuccessMs ≥` момента армирования → Fresh (окно сбрасывается), иначе CatchingUp; вне окна: ошибка → Failed, иначе Fresh. Восстановленная ошибка без новой попытки (PAUSED) → Failed; `morePending` не завершает окно.
2. **`SyncRuntime.foregroundAt`** ([SyncRuntime.kt](../../core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt)): `StateFlow<Long?>`, заполняется в `onForeground()`; параметр `nowMs` с дефолтом для тестов.
3. **Индикатор в rail**: рендер `SyncIndicator` + `SyncIndicatorPhase` в [ui/design/.../SyncIndicator.kt](../../ui/design/src/main/kotlin/app/plasmatv/design/SyncIndicator.kt) (под логотипом, зона зарезервирована — пункты не сдвигаются; `focusable` нет; вход/выход `motionMedium`, «Меньше анимаций» — мгновенно); фазы с таймингами — `SyncIndicatorController` в [app-tv/.../ui/sync/SyncIndicatorController.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncIndicatorController.kt): «Синхронизация…» не раньше чем через 1 с (не мигает на быстром LAN/кеше); «Обновлено» (1,8 с) и «Нет связи с облаком» (3 с) только после видимой «Синхронизации…»; отказ без видимой «Синхронизации…» тихий. Строки RU/EN в ресурсах `ui/design` (`values`, `values-en`), резолв по языку профиля через конфигурационный контекст (`ProfileLanguage` не меняет конфигурацию — иначе системная локаль бралась бы вместо языковой настройки профиля). Токены: `PlasmaSize.SyncIndicatorSpinner/SpinnerSmall/Mark/Zone`, `SyncAwareBlock`; иконка `ic_cloud_off` + `PlasmaIcon.CloudOff`. `NavRail` получил параметры `syncPhase`/`syncAnimate`; `PlasmaShell` связывает: вне плеера, на тяжёлых экранах (главная, каталог, карточка, раздачи) дуга статична (6.1 п. 6).
4. **Общий held-механизм** [FocusHeld.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/FocusHeld.kt): политика «держать под фокусом» вынесена из `CatalogFeed` (A58) — `focus(key)`/`submit(key, value, force, changes)`; `CatalogFeed` переведён на него (`Entry.held` и релиз в `approach()` удалены), поведение не изменено (73 тестов A58 зелёные).
5. **`SyncAwareSection`** (ДС §7.8): обёртка в `ui/design` — блок фиксированной высоты `surface1` + 1 dp `surface3`, `radiusMd`, статичная дуга + «Обновляем данные…» + подпись причины; не фокусируется. **Не подключена к экранам — часть 2** (SYNC-UI-HOLD, RECO-SYNC-FRESH, DETAILS-REACTIVE-LAST).
6. **Реестр и сверка**: [shared-components.md](../agents/shared-components.md) — добавлены `SyncFreshnessTracker`, `SyncIndicatorController`, `FocusHeld`, `SyncIndicator`, `SyncAwareSection`; дата обновлена. Сверка ДС §7.1/§7.8 с реализацией и макетами — расхождений нет (позиции свёрнутого 56 dp / раскрытого 62–64 dp совпадают с макетами в пределах ±4 dp).

## Что проверено

| Проверка | Команда | Результат |
| --- | --- | --- |
| Юнит `core:sync` | `./gradlew :core:sync:test` | BUILD SUCCESSFUL, 74 теста, 0 падений; `SyncFreshnessTest` 14 тестов (старт, нет маршрутов, сеть, передний план ±порог, один упал из нескольких, восстановленная ошибка, `morePending`, успех старше армирования), `SyncRuntimeFailureTest` +1 (`onForeground` пишет время) |
| Юнит + lint | `./gradlew :core:sync:test :app-tv:testDebugUnitTest :ui:design:testDebugUnitTest :app-tv:lintDebug` (2026-12-16, 1m 11s, код 0) | BUILD SUCCESSFUL; `FocusHeldTest` 6/0, `SyncIndicatorControllerTest` 7/0 (порог 1 с, тихий отказ, повторный цикл), `CatalogFeedTest` 73/0 — A58 не изменился; `:ui:design:testDebugUnitTest` NO-SOURCE (в модуле тестов нет); `:app-tv:lintDebug` без новых замечаний |
| Эмулятор `tv34` | зонд `SyncIndicatorProbe` (`am instrument`, 1920×1080, density 320) | **PASS**: свёрнутый — верх 56.0 dp (макет 56), центр 36.0 dp (центр колонки 36); раскрытый — верх 64.0 dp (макет 64), центр 26 dp (макет 26, ±4 — унаследованный паддинг rail 16 dp против 20 dp макета); фокус в «Главная», пункты не сдвинуты; строка «Синхронизация…» на языке профиля (RU). Скриншоты: `/tmp/opencode/sync-indicator/collapsed.png`, `expanded.png` — сверены с макетами визуально |
| Физический ТВ | не выполнялся | — |

Первый полный прогон проверок (до правки резолва строк): 1m 47s, код 0; повторный после правки — 1m 11s, код 0.

## Что НЕ проверено

- **Физический ТВ / аппаратная приёмка** — «→ A02, не проверено» (HDR/DV/AFR, декодирование, читаемость с дивана).
- **Цепочка «реальная свежесть → индикатор» на эмуляторе**: зонд инжектирует фазу `Syncing` в `NavRail`; переходы `SyncFreshness` и тайминги фаз проверены юнит-тестами, реальный обмен провайдеров на эмуляторе не запускался.
- **`SyncAwareSection` на экранах** — часть 2 (не подключена).
- Пять щелей из исследования (SYNC-UI-HOLD, RECO-SYNC-FRESH, DETAILS-REACTIVE-LAST) — часть 2.
- «Нет связи с облаком» при старте без сети: `SyncAndroidLifecycle` ставит `onNetworkChanged(false)` до первого колбэка — состояние Failed в этот момент невидимо индикатором (требование ДС: «Нет связи» только после видимой «Синхронизации…»); поведение согласовано, но живым сетевым отказом не проверено.

## Версии

JDK 21.0.13.1; Android SDK `platforms;android-37.0` (compileSdk 37); AGP 9.5.1; Kotlin 2.4.21; Compose BOM 2026.09.00; kotlinx-coroutines 1.11.0; pnpm 12.5.1 / Node 24.15.0 (сборка веб-каркаса телефона в `assets/remote/`).

## Риски и оставшиеся вопросы

- Раскрытый индикатор: левый край 16 dp (падинг rail, унаследован от логотипа) против 20 dp макета — в пределах ±4 dp; правку паддения не делал (затронула бы весь rail).
- `SyncFreshness` начинается с `Fresh` до первой эмиссии статусов — индикатор в этот момент скрыт (корректно: обмен ещё не начался).
- Восстановленная ошибка PAUSED-маршрута даёт Failed без новой попытки — по правилу ДС (ошибка → Failed); тест закреплён.
- Часть 2 (подключение `SyncAwareSection` и щели) — отдельные задачи по дорожной карте.

## Изменённые файлы

- `core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncFreshness.kt` (новый), `SyncRuntime.kt` (`foregroundAt`, `nowMs`)
- `core/sync/src/test/kotlin/app/plasmatv/core/sync/SyncFreshnessTest.kt` (новый), `SyncRuntimeFailureTest.kt` (+тест)
- `ui/design/src/main/kotlin/app/plasmatv/design/SyncIndicator.kt` (новый), `NavRail.kt`, `Spinner.kt` (параметр `size`), `Settings.kt` (`CloudOff`), `Tokens.kt` (токены индикатора)
- `ui/design/src/main/res/drawable/ic_cloud_off.xml`, `res/values/strings.xml`, `res/values-en/strings.xml` (новые)
- `ui/design/build.gradle.kts`, `gradle/libs.versions.toml` (`androidx-compose-animation`)
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/FocusHeld.kt` (новый), `ui/sync/SyncIndicatorController.kt` (новый), `ui/home/CatalogFeed.kt` (перевод на `FocusHeld`), `di/AppContainer.kt` (`freshness`, `syncIndicator`), `ui/PlasmaShell.kt` (связка)
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/FocusHeldTest.kt`, `ui/sync/SyncIndicatorControllerTest.kt` (новые)
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/sync/SyncIndicatorProbe.kt` (новый), `androidTest/AndroidManifest.xml` (регистрация зонда)
- `docs/agents/shared-components.md` (реестр)