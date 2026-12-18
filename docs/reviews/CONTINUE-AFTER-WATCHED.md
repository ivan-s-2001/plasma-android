# CONTINUE-AFTER-WATCHED — отмеченный просмотренным фильм остаётся в «Продолжить просмотр»

> **Дата:** 2026-12-15 · **Источник:** владелец (ТВ): начал смотреть фильм, отметил просмотренным — он не пропадает из ряда «Продолжить просмотр» на главной.
> **Связанные:** [решения 2026-11-17](../11-decisions.md#продолжить-просмотр-2026-11-17), [дизайн-система 7.3a](../design/18-design-system.md), [29-recommendations](../29-recommendations.md#продолжить-просмотр-следующая-и-новая-серия), [реестр общих компонентов](../agents/shared-components.md).

## Причина

Ряд «Продолжить просмотр» строится в `WatchHistory.observeContinue` → `continueEntries(rows, limit)`: последний просмотр каждого тайтла, фильтр — позиция ≥ `ProgressPolicy.MIN_RESUME_MS` и строка не `finished`. Таблица `watched` (`WatchHistory.setWatched`, куда пишут обе отметки — кнопка карточки `DetailsViewModel.setWatched` и пункт меню `TitleMenu.MARK_WATCHED`) в этом фильтре **не читается вообще**. Отметка меняет только статус карточки (`WatchStates.of` → `markIsNewer && mark.watched` → не `InProgress`), но ряд — второй механизм без этого правила: строка прогресса остаётся (`finished=false`, позиция ≥ 30 с), фильм остаётся в ряду.

Это не кеш и не поток: `observeContinue` — живой Room-поток (`observeRecent`), отметка до него доходит; не хватает именно правила отметки. `WatchStates` уже содержит правило («более поздняя ручная отметка перекрывает более ранний тик прогресса») — ряд его не использовал.

## Исправление (переиспользование, без второго источника правды)

- `WatchStates.markedWatched(row, mark)` — одно правило для обоих мест: ручная отметка `watched` не старше строки прогресса перекрывает просмотр. `WatchStates.leafState` теперь использует его (поведение статусов карточки не изменилось), `continueEntries` — тоже.
- `WatchHistory.observeContinue` объединяет `dao.observeRecent(200)` с `dao.observeAllWatched(profile)`; `continueEntries` отбрасывает тайтл, если его последняя строка прогресса перекрыта отметкой. Снятие отметки (`watched=false`) правило не перекрывает — фильм возвращается в ряд, пока прогресс остался.
- `RemoteBackendImpl` (`LibraryContinueArgs`, «Продолжить» телефона) получает те же отметки — один механизм для главной, ряда телефона и Watch Next (`AppContainer` → `WatchNextPublisher` через тот же `observeContinue`).
- `continueEntries` вынесен из класса `WatchHistory` в функцию верхнего уровня того же файла (чистая функция над строками и отметками — тестируется без Room; вызовы: `observeContinue`, `RemoteBackendImpl`).
- `UiProbe` (эмуляторная проба, androidTest): аргумент `-e markAtSeconds N` — отметка фильма на N-й секунде показа главной; очистка пробы теперь удаляет и watched-строки своих тайтлов.

## Правила для сериала (из документов, не придуманы)

- [11-decisions 2026-11-17](../11-decisions.md#продолжить-просмотр-2026-11-17): «последний просмотр каждого фильма/сериала, если он не досмотрен и позиция ≥ 30 с». Ручная отметка текущей серии = досмотренный последний просмотр → сериал уходит из ряда.
- [Дизайн-система 7.3a](../design/18-design-system.md) / `WatchStates`: серия следует за последним просмотром — если последний просмотр отмечен просмотренным, у серии нет статуса «Смотрю», ряд её убирает.
- [29-recommendations](../29-recommendations.md#продолжить-просмотр-следующая-и-новая-серия): карточка «следующая/новая серия» появляется только когда последний просмотр — **досмотренная** серия (`upNextSeeds` требует `progress.finished`). Manual-отметка недосмотренной серии семенем не становится → сериал уходит из ряда целиком, без up-next карточки.
- «Отметка всего сериала» в UI отсутствует: `DetailsViewModel.setWatched` для сериала требует эпизод, `watchKeyOf` без эпизода возвращает `null` (пункт меню не показывается), `RemoteBackendImpl` на сериал без эпизода отвечает `BAD_REQUEST`. existуют только отметки эпизодов.

## Тесты

Новый `app-tv/src/test/kotlin/app/plasmatv/tv/data/history/WatchContinueTest.kt` (7 тестов). **Красный до исправления** (фильтр временно убран, прогон 2026-12-15 22:40, `--tests '*ContinueEntriesTest*'`, exit 1): упали 3 — «movie marked watched leaves the row — both mark paths use the same key» (обе пути отметки: `MediaId.key` карточки и `watchKeyOf` меню равны, отметка по ключу меню должна убирать фильм), «series follows its latest viewing» (отметка последней серии), «one rule for the card status and the continue row» (сценарий «свежая отметка → ряд убирает»). После исправления — зелёные; тест «one rule…» сверяет `WatchStates.of` и `continueEntries` на одних строках: статус «Просмотрено» ⟺ ряда нет — правило одно. Также зелёные до и после: фильм без отметки в ряду, ниже порога — нет, снятие отметки возвращает фильм, свежий просмотр перекрывает старую отметку, досмотренный просмотр в ряд не возвращается.

## Проверки

- `./gradlew :app-tv:testDebugUnitTest --tests '*Watch*' --tests '*Home*' :app-tv:lintDebug` — 2026-12-15 22:47, exit 0, BUILD SUCCESSFUL 32 с; 97 тестов, 0 падений (`WatchContinueTest` 7/7, `WatchStatesTest`, `WatchNextSelectionTest`, `WatchNextUpdatesTest`, `HomeRowsTest` и др.), lint без ошибок.
- `./gradlew :app-tv:testDebugUnitTest` (полный прогон модуля) — 2026-12-15 22:49, exit 0, BUILD SUCCESSFUL 1 м 11 с; 1282 тестов, 0 падений.
- `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` — 2026-12-15 22:51, exit 0.
- **Эмулятор tv34** (`emulator-5554`, холодный запуск без снапшота, API 34; физический ТВ не тронут):
  - Проба `UiProbe -e screen home -e markAtSeconds 40 -e seconds 90`: снимок 23:14:47 — ряд «Продолжить просмотр» = «Игра престолов» (С1 Э2 · ещё 35 мин) + «Интерстеллар» (ещё 1 ч 59 мин); отметка `setWatched(tmdb:movie:157336, true)` на 40-й секунде; снимок 23:15:50 — в ряду остался только «Игра престолов», «Интерстеллар» исчез без перезапуска экрана (живой поток).
  - Проба №3 (`-e screen home -e seconds 70`), путь меню: долгое OK на «Игра престолов» → «Отметить просмотренным» (снимок меню 23:16:58: «Продолжить», «Отметить просмотренным», «Открыть карточку», «В избранное») → снимок 23:17:25 — ряд «Продолжить просмотр» = только «Интерстеллар»: серия ушла по существующему правилу (последний просмотр отмечен), up-next карточка не появилась (последний просмотр не досмотрен).
  - Очистка: проба №4 (`-e screen home -e seconds 10`, новый APK с очисткой watched-строк) — «home probe done, test history removed»; `uiautomator dump` после запуска приложения: заголовка «Продолжить просмотр» и карточек пробных тайтлов нет (только кнопка модалки синхронизации «Продолжить без синхронизации» — состояние облака эмулятора, не данные пробы). Эмулятор остановлен `emu kill`, `adb devices` — только физический ТВ.
- На эмуляторе поверх главной висит модалка «Нужен вход в Google» (состояние синхронизации эмулятора, не связано с задачей); закрыта «Продолжить без синхронизации» клавишами до снимков.

## Не проверено

- Физический ТВ / A02 (аппаратные пункты задачи не касались; ТВ не трогать).
- Снятие отметки на эмуляторе (проверено юнит-тестом: фильм возвращается в ряд).
- «Продолжить» телефона и Watch Next на живых устройствах — изменение данных (`continueEntries`) покрыто юнит-тестом и тем же механизмом, что главная; отдельный прогон пульта не выполнялся.
- HDR/DV/AFR и декодирование — вне объёма задачи.

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/data/history/WatchStates.kt` — `markedWatched`, `leafState` через него.
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/history/WatchHistory.kt` — `observeContinue` с отметками; `continueEntries` верхним уровнем с фильтром отметки.
- `app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt` — `continueEntries(watch.rows, watch.marks, …)`.
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/history/WatchContinueTest.kt` — новый тест (7).
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/UiProbe.kt` — `markAtSeconds`, очистка watched-строк пробы.
- `docs/reviews/CONTINUE-AFTER-WATCHED.md` — этот отчёт.