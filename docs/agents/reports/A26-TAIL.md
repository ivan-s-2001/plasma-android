# A26-TAIL — хвосты Watch Next

2026-12-07 · ветка `contributor/pinniped` · находки P3 из [REV-A26](../reviews/REV-A26.md#повторное-ревью), предыдущий отчёт — [FIX-A26](FIX-A26.md).

## Изменения

| Пункт | Что изменилось | Коммит |
| --- | --- | --- |
| F6 | Копии из `SeriesAiringCache` любого возраста (`peek`) читаются до сетевых запросов, вне бюджета 12 с. NEW вычисляется по копии с отметками просмотра и окном 28 дней; неудачный запрос не стирает известные данные. Без копии, как раньше, сохраняется уже опубликованная строка NEW. | `0706f36` |
| N1 | Неудавшееся описание продолжения запрашивается повторно: через 15 с, дальше с удвоением паузы до 1 ч, пока не получено. Строка публикуется сразу и обновляется после успешного запроса. | `7a54829` |
| N2 | Замок обновления — на сериал, а не на 1/32 сериалов. Свежая копия отдаётся без замка. | `53d0abe` |
| N3 | Порог CONTINUE — `ProgressPolicy.MIN_RESUME_MS` (30 с) вместо 60 с. | `e52282d` |

**Порог N3.** [Синхронизация](../../14-sync.md) порог «Продолжить» не задаёт. Его задаёт [решение владельца 2026-11-29](../../11-decisions.md#плеер-возврат-пороги-и-остановка-сессии-владелец-2026-11-29): «Продолжить» с 30 с. Значение «≥60 с» в строке A26 дорожной карты описывало реализацию; строка исправлена, правило записано в [дизайн-системе, раздел 14](../../design/18-design-system.md#14-требования-платформы-android-tv-не-экраны-но-часть-ощущения-родного-приложения).

## Тесты

Каждый тест прогнан без своей правки и упал, с правкой прошёл. Команда: `./gradlew :app-tv:testDebugUnitTest --tests '*WatchNext*' --tests '*SeriesAiring*'` (без правки exit 1, с правкой exit 0).

| Пункт | Тест | Как получено падение |
| --- | --- | --- |
| F6 | `WatchNextUpdatesTest` «F6 a failed refresh decides by the older copy…», `SeriesAiringCacheTest` «F6 the stored copy is readable…» | мутация: чтение копии отключено (без правки нового API нет, тесты не компилируются) |
| N1 | `WatchNextUpdatesTest` «N1 a failed description is requested again and then published» | до правки |
| N2 | `SeriesAiringCacheTest` «N2 a hanging refresh delays no other series» | до правки |
| N3 | `WatchNextSelectionTest` «N3 a viewing from the continue threshold…» | до правки |

`WatchNextRereviewProofTest` удалён: он закреплял найденное поведение N1–N3. Упоминание файла в REV-A26 — историческое.

## Прогоны

Gradle 9.9.1, AVD `tv34`. Новые зависимости не добавлялись.

| Команда / проверка | Код выхода | Время | Результат |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 | 1 мин 39 с | 201 задача (72 выполнено, остальные из кеша или up-to-date); 850 результатов тестов, 4 пропуска, 0 падений; lint — 0 ошибок, 41 предупреждение, 1 подсказка |
| `./gradlew :app-tv:assembleDebugAndroidTest` | 0 | — | успех |
| `emulator -avd tv34 -read-only -no-snapshot-save -no-window -no-audio -port 5606` | — | — | загрузился; других устройств не было |
| `adb install -r` приложения и зонда | 0 | — | `Success` |
| `WatchNextReviewProbe -e scenario tail` | 0 | 22 с | ниже |
| `WatchNextReviewProbe`: `new`, `stale`, `full`, `profile`, `seed` → `force-stop` → `restarted`, `slow` | 0 | 3 / 18 / 0 / 3 / 3 / 11 / 78 с | все `INSTRUMENTATION_CODE: -1`; регрессий F1–F5 нет |
| `WatchNextProbe` | 0 | 1 с | `OK` |
| `adb -s emulator-5606 emu kill` | 0 | — | `OK: killing emulator` |

Сценарий `tail` (реальный `AppContainer`, локальный поддельный TMDB, системный TvProvider):

```
N3 movie at 45 s: CONTINUE after 107 ms
N1 catalog hangs: title=Review poster=null
N1 catalog back, no new progress: art after 14007 ms, title=Movie 950 poster=http://127.0.0.1:38261/t/p/w342/p950.jpg
N3 favourite series, S1E1 at 45 s: rows=[tmdb:movie:950 CONTINUE, tmdb:tv:901 CONTINUE]
F6 copy 2 days old, catalog hangs, back to the profile: NEW after 103 ms, rows=[tmdb:movie:950 CONTINUE, tmdb:tv:901 NEW]
F6 S1E2 marked watched offline: NEW removed after 105 ms, rows=[tmdb:movie:950 CONTINUE]
```

N2 проверен только JVM-тестом.

## Не проверено и риски

- Реальный TMDB, часовой таймер по настенным часам.
- → A02, не проверено: лаунчер Google TV, вид арта, открытие строки с лаунчера.
- Копии сериалов старше 14 дней удаляются при очередном успешном обновлении другого сериала; без копии действует только сохранение опубликованной строки.
- Правило F2 по-прежнему ждёт подтверждения владельца.

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt`, `WatchNextSelection.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt`, `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`
- тесты `WatchNextUpdatesTest.kt`, `WatchNextSelectionTest.kt`, `SeriesAiringCacheTest.kt`; зонд `WatchNextReviewProbe.kt`
- `docs/10-roadmap.md`, `docs/design/18-design-system.md`, этот отчёт
