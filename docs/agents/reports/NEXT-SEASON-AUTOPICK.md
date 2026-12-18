# NEXT-SEASON-AUTOPICK — следующая серия из другой раздачи через автоподбор (A10)

2026-12-16, ветка `next-season-autopick` (без префикса аккаунта). Контракт — `.orchestration/queue/175-next-season-autopick.md`, решение владельца 2026-12-16 — [11-decisions](../../11-decisions.md#решения).

## Что сделано (по пунктам приёмки контракта)

1. **`NextRelease.kt` (новый)** — три чистые функции без корутин/Android/сети:
   - `nextAiredEpisode(current, details)` — переиспользует `nextEpisode` из [UpNext.kt:49](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/UpNext.kt#L49) (не копирует); `lastAiredEpisode == null` → `null`; результат позже `lastAired` по (сезон, серия) → `null` — сравнение как в `upNextOf` ([UpNext.kt:31](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/UpNext.kt#L31)).
   - `preferSameVoice(ranked, current)` — три яруса (студия `trim().lowercase()`, вид перевода через `AutoPick.voiceKinds`, остальные), порядок внутри яруса сохраняется; у `current` пустые `voices` и `voiceKinds` → список без изменений.
   - `pickNextRelease(found, current, next, prefs, tv, context)` — `AutoPick.choose` (фильтры сезона/серии/качества не дублируются), `NotFound` → `null`, из `Picked.ranked` исключается текущая раздача (`infoHash` или `locator`), затем `preferSameVoice` → `firstOrNull()`.
2. **`PlaybackLibrary.pickNextRelease`** — `searchReleases(null, false)`, `loadCapabilities()` (null → `null`), `loadMeasuredSpeed()`, `details()`, контекст через существующий `autoPickContext` ([WatchPick.kt:97](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/WatchPick.kt#L97)); расчёт в `withContext(Dispatchers.Default)`. Исключения поиска → `null` через `playbackDataOrNull` (он пробрасывает `CancellationException`).
3. **`PlaybackScreen.kt`** — изменён только блок `produceState` для `next`: ветка `EpisodePlan.next == null` заменена на автоподбор по TMDB (`prefs.enabled`, `nextAiredEpisode`, `library.pickNextRelease`, `NextEpisode(reliable = true)` с `PlaybackChoice(source, ref, requireExact = true)`). Ветки `row.displaced || row.conflicting` и найденной серии не тронуты, ключи `produceState` не изменены, `@Composable`-функции не тронуты.
4. **Документы** — [05-tv-ux.md:30](../../05-tv-ux.md) заменён точечно; новый пункт решения 2026-12-16 добавлен в начало списка решений [11-decisions.md](../../11-decisions.md).
5. **Тесты** — [NextReleaseTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/NextReleaseTest.kt), 10 тестов по контракту (1–5 — `nextAiredEpisode`, 6–8 — `preferSameVoice`, 9–10 — `pickNextRelease`). Общий билдер фикстур в существующих тестах отсутствует (все хелперы `private` в своих классах), поэтому в тесте локальный `release(...)`.

## Прогоны (2026-12-16, JDK 21.0.13.1, Gradle 9.9.1)

| № | Команда | Код · время · вывод |
| --- | --- | --- |
| 1 | `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*NextReleaseTest*'` | 0 · 1м 5с · BUILD SUCCESSFUL; `TEST-app.plasmatv.tv.playback.NextReleaseTest.xml`: `tests="10" skipped="0" failures="0" errors="0"` |
| 2 | `./gradlew --no-daemon :app-tv:testDebugUnitTest :app-tv:lintDebug` | 0 · 1м 34с · BUILD SUCCESSFUL (включает NextReleaseTest) |
| доп. | `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` (обязательная команда исполнителя, §4) | 0 · 32с · BUILD SUCCESSFUL, 208 задач |
| 7a | `python3 tools/check-privacy.py` | 0 · `privacy: 0 hits` |
| 7b | `python3 docs/agents/check-links.py docs/05-tv-ux.md docs/11-decisions.md` | 0 · без битых ссылок |
| 5 | `grep -n "fun nextEpisode" -r app-tv/src/main` | ровно одна строка: `UpNext.kt:49` — логика не скопирована |
| 3 | `git diff main --stat` | см. ниже, после коммита |
| 4 | `git diff main -- .../PlaybackScreen.kt` | 15 строк диффа (1 удалённая + 14 добавленных), только блок `produceState` для `next` |

## Мутации (вернуты после каждой; команды `--tests '*NextReleaseTest*'`)

| Мутация | Результат |
| --- | --- |
| Убрать проверку «не вышла» в `nextAiredEpisode` (`return next` вместо `takeIf`) | FAILED: `NextReleaseTest > следующая серия ещё не вышла - карточки нет FAILED`, 10 tests completed, 1 failed · BUILD FAILED in 11s |
| Убрать исключение текущей раздачи в `pickNextRelease` | FAILED: `NextReleaseTest > текущая раздача не возвращается - берётся другая FAILED`, 10 tests completed, 1 failed · BUILD FAILED in 12s |
| Убрать ярус студии в `preferSameVoice` | FAILED: `NextReleaseTest > та же студия озвучки - первыми, порядок внутри яруса сохраняется FAILED`, 10 tests completed, 1 failed · BUILD FAILED in 11s |

После откатов все три мутации-тесты зелёные (прогон №2 выше).

## Что НЕ проверено

- **Эмулятор: не проверено, проверит координатор** (контракт, п. 8: нужен реальный поиск раздач). UI не менялся, новых состояний нет.
- Аппаратная проверка → A02, не проверено.
- Live-сервисы (TMDB, JacRed/Jackett) без переменных окружения не запускались.

## Риски и вопросы

- Карточка «Следующая серия» показывает подпись `player_same_release` («Та же раздача») — для карточки из другой раздачи подпись неточна. Контракт запрещает менять ресурсы строк и макет; дефект вне объёма, оставлен как есть.
- `library.details()` в новой ветке вызывается повторно (уже вызывался в `library.rows(...)`); это прямое указание контракта, кеш не добавлялся.
- Поиск раздач (`searchReleases(null, false)`) запускается при запуске последней серии раздачи — как в решении; без автоподбора и для невышедшей серии карточки нет.

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/NextRelease.kt` (новый)
- `app-tv/src/test/kotlin/app/plasmatv/tv/playback/NextReleaseTest.kt` (новый)
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackLibrary.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt`
- `docs/05-tv-ux.md`
- `docs/11-decisions.md`
- `docs/agents/reports/NEXT-SEASON-AUTOPICK.md` (этот отчёт)