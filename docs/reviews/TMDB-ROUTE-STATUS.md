# 206 · TMDB-ROUTE-STATUS: «Текущие маршруты» висят на «Проверяем…»

> **Баг (владелец, 2026-12-20, ТВ на 1.1.1):** «Настройки → Каталог → Источники TMDB»: карточка
> «Текущие маршруты» постоянно «Проверяем…». **База:** `main` (1.1.1). **Вёрстка не менялась** (макеты
> одобрены) — правка только логики статуса. **Версию не меняли, push не делали.**

## 1. Что сделано — по пунктам приёмки

| # | Пункт приёмки | Статус | Где | Свидетельство |
| --- | --- | --- | --- | --- |
| 1 | Активно определить маршрут при неизвестном виде/смене режима/списка: «Авто» — тот же перебор (`HostRace`, кандидаты текущей маршрутизации, без дублирования логики выбора); «Только напрямую»/«Выбранный» — одна проба единственного хоста; ключ только хосту данных | выполнено | `app-tv/src/main/kotlin/app/plasmatv/tv/data/services/TmdbRouteResolver.kt` (перебор `raceHosts` / одиночная проба), `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt:438-458` (`resolveTmdbRoute`: кандидаты из `tmdbConfigFrom`/`tmdbImageRouting`, ключ только DATA) | юнит-тесты `TmdbRouteResolutionTest`: `auto enumeration finds the first answering host`, `direct mode probes only its single host`, `the mode decides the hosts the card probes`; эмулятор `tv34`: холодный старт без захода в каталог — оба маршрута показаны |
| 2 | Результат пробы — в то же состояние, которое наблюдает карточка (один источник правды) | выполнено | `TmdbCatalogProvider.recordProbedRoute` (`providers/catalog/tmdb/.../TmdbCatalogProvider.kt:186-192`), `TmdbImageFailover.recordProbedRoute` (`app-tv/.../TmdbImageFailover.kt:94-97`); запись в `AppContainer.resolveTmdbRoute` | юнит-тест `the probed route lands in the state the card observes`; на эмуляторе карточка показывает маршрут, записанный пробой (наблюдение и каталог не расходятся) |
| 3 | Карточка всегда заканчивает «Проверяем…»: хост либо «Не отвечает» (строка переиспользована у JacRed), с таймаутом проб JacRed; отмена при уходе с экрана | выполнено | `TmdbSourcesSection.kt:97-113` (`LaunchedEffect(routeKey, …)`, отмена с уходом экрана), `:139-144` (`routeText`: хост → «Не отвечает» → «Проверяем…»); таймаут `FailoverTiming.HOST_LIMIT_MS` (тот же, что у проб JacRed, `DefaultSearchCoordinator.SERVER_LIMIT_MS`) | юнит-тесты `a hanging host ends the check within the timeout`, `cancellation propagates out of the resolver`; источник-тест `the card always ends checking…` |
| 4 | Убрать сравнение по ссылке у наблюдения картинок; сопоставлять по значению конфигурации | выполнено | `TmdbImageFailover.kt:43-53` (`tmdbImageRouteFrom`: `sources == config && candidates == routing.candidates`), `TmdbSourcesSection.kt:93-95` | юнит-тест `a recreated routing state does not discard the observed image route`; мутация M1 (вернуть `=== imageRouting`) уронила источник-тест |
| 5 | `probe`/`probeImage`: любые исключения кроме отмены → `Down` | выполнено | `TmdbProxyChecks.kt:56-61, 74-79` (`catch CancellationException → throw; catch Exception → Down`) | юнит-тесты `any probe failure ends the check with Down`, `a cancelled probe surfaces cancellation, not Down`; мутации M3, M4 пойманы |

Дополнительно найдено и исправлено по ходу проверки эмулятора: карточка должна показывать и результат
пробы, когда наблюдение пустое и запись не произошла (вставка детерминированного резолвера в
`androidTest` это вскрыла) — `TmdbSourcesSection.kt:104-113, 139-144` (`dataResolved`/`imageResolved`
как отображение результата проверки; основной источник — наблюдение).

## 2. Прогоны (финальное состояние ветки)

| Команда | Код выхода | Время (UTC) | Ключевые строки |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0 | 2026-12-20 11:09:22 → 11:10:40 | `BUILD SUCCESSFUL in 1m 18s` |
| `./gradlew :app-tv:testDebugUnitTest --tests '*TmdbRouteResolutionTest*' --tests '*TmdbRouteStatusSourceTest*' --tests '*TmdbProxyChecksTest*'` | 0 | адресно, до полного прогона | 21 тестов, без падений |
| `python3 tools/check-privacy.py` | 0 | 2026-12-20 | `privacy: 0 hits` |
| `python3 tools/check-i18n-literals.py` | 0 | 2026-12-20 | без находок |
| `adb -s emulator-5554 shell am instrument -w -e mode coldroute app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.TmdbSourcesProbe` | 0 (`INSTRUMENTATION_CODE: -1`) | 2026-12-20 | `карточка «Текущие маршруты» завершена`; `карточка: \| Данные \| api.themoviedb.org \| Картинки \| image.tmdb.org` |
| `adb -s emulator-5554 shell am instrument -w …TmdbSourcesProbe` (полный проход пультом) | 0 (`INSTRUMENTATION_CODE: -1`) | 2026-12-20 | карточка с хостами после смены режимов; удалённый собственный источник восстановил официальный маршрут |

Эмулятор `tv34` (Android 14, 1920×1080, headless `-no-window`); после прогонов `adb emu kill`,
`adb devices` — пусто.

## 3. Мутации

| Мутация | Результат |
| --- | --- |
| M1: вернуть `route === imageRouting` в наблюдение картинок | упал `TmdbRouteStatusSourceTest` (`=== imageRouting` в исходнике) — поймана |
| M2: проба всегда `Ok` | упал `auto enumeration finds the first answering host` (побеждает мёртвый хост) — поймана |
| M3: `probe` глотает `CancellationException` | первый прогон выжил (резолвер-тест не ловил) → добавлен `a cancelled probe surfaces cancellation, not Down`; повторный прогон упал — поймана |
| M4: ключ уходит на хост картинок | упал `the image probe never carries the key` — поймана |
| M5: `recordProbedRoute` — no-op | упал `the probed route lands in the state the card observes` — поймана |
| M6: убрать таймаут вокруг пробы | упал `a hanging host ends the check within the timeout` (>5 с) — поймана |

Все мутации откатаны из резервных копий (не `git checkout`, чтобы не потерять незакоммиченные правки).

## 4. Визуальная проверка

`docs/reviews/TMDB-ROUTE-STATUS/tmdb-route-status-coldstart.png` — `tv34`, холодный старт, экран открыт
сразу (без захода в каталог): карточка «Текущие маршруты» показывает `Данные: api.themoviedb.org` и
`Картинки: image.tmdb.org` — «Проверяем…» не висит; бейдж «Сейчас» на официальном хосте данных.
Сравнение: макеты одобрены, вёрстка не менялась — изменён только текст статуса карточки; отклонений по
размерам нет (правка текстовая). «Не отвечает» на эмуляторе визуально не воспроизводился (сеть была
доступна) — путь закрыт юнит-тестом таймаута и источником-тестом строки.

## 5. Что НЕ проверено

- Физический ТВ — не трогали; аппаратные пункты → A02, не проверено.
- «Не отвечает» на эмуляторе визуально — см. выше (сеть доступна, пробы прошли).
- Режимы «Только напрямую»/«Выбранный» на эмуляторе с живым хостом — покрыты юнит-тестами одиночной
  пробы; на эмуляторе полный проход пультом прошёл с детерминированным резолвером.

## 6. Риски и вопросы

- Открытие экрана добавляет до двух лёгких проб (данные + картинки), ограниченных `HOST_LIMIT_MS`
  (10 с) и отменяемых уходом с экрана; ключ уходит только хосту данных.
- Пустой ключ: карточка данных показывает «Не отвечает» (проба невозможна) — прежний крайний случай,
  теперь ограничен, а не вечное «Проверяем…».
- «Выбранный» с невалидным выбранным хостом: кандидатов нет → карточка остаётся на «Проверяем…» —
  прежний поведение, вне объёма задачи.
- Дефектов вне объёма не найдено.

## 7. Версии инструментов и изменённые файлы

JDK 21.0.13; Gradle 9.9.1; Android SDK emulator `tv34` (API 34); pnpm 12.5.1 (сборка веб-каркаса, без изменений).

Изменено:
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/services/TmdbProxyChecks.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/services/TmdbRouteResolver.kt` (новый)
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/services/TmdbImageFailover.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TmdbSourcesSection.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt`
- `providers/catalog/tmdb/src/main/kotlin/app/plasmatv/providers/catalog/tmdb/TmdbCatalogProvider.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/services/TmdbRouteResolutionTest.kt` (новый)
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TmdbRouteStatusSourceTest.kt` (новый)
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TmdbSourcesProbe.kt`
- `docs/reviews/TMDB-ROUTE-STATUS.md`, `docs/reviews/TMDB-ROUTE-STATUS/tmdb-route-status-coldstart.png` (новые)
