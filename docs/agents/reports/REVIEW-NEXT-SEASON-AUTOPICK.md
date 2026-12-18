# REVIEW-NEXT-SEASON-AUTOPICK — ревью ветки Qwen и подпись карточки

2026-12-16. Объект: коммит e1993e34 (`NEXT-SEASON-AUTOPICK`, контракт `.orchestration/queue/175-next-season-autopick.md`, [отчёт исполнителя](NEXT-SEASON-AUTOPICK.md)).

## Находки

| № | Ось | Место | Проблема | Исправление | Серьёзность | Статус |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | корректность | `PlaybackScreen.kt:151-156` | Ветка автоподбора входила при любом `row == null`, в т.ч. когда `library.rows` упал (`playbackDataOrNull` → `orEmpty()`) или текущий файл не найден в составе: следующая серия могла быть в этой же раздаче, а карточка вела в другую | Требовать `rows.firstOrNull { it.source == current }`, иначе выход (как раньше: карточки нет) | важно | исправлено, 30c4a821 |
| 2 | корректность | `PlaybackScreen.kt:154` | Эпизод бралась из `state.episode` (одна серия); файл С3Э9–10 → «следующая» = С3Э10, уже просмотренная; `EpisodePlan.next` считает от `lastRef` | Брать `currentRow.episodeRefs.lastOrNull() ?: state.episode` | важно | исправлено, 30c4a821 |
| 3 | корректность | `PlaybackLibrary.kt:117` | `loadCapabilities()` без `playbackDataOrNull`: исключение вылетает из `produceState` (контракт: ошибки → `null`). Дорогой поиск шёл до дешёвого `details()` | Обернуть; `details()` первым | мелочь (по факту важно для устойчивости) | исправлено, 30c4a821 |
| 4 | корректность | `NextRelease.kt:19` | `nextAiredEpisode` без проверок `upNextOf`: `last.season < 1`, `lastAired.ref.series != current.series`. Сейчас спасает фильтр `seasons`, но защита неявная | Добавить `if (current.season < 1) return null` | мелочь | не исправлено |
| 5 | корректность | `PlaybackScreen.kt:146` | Каждая смена `state.episode`/`ready` пересчитывает `rows` и (на последней серии) повторяет поиск; поиск без таймаута (по контракту), кеш `loadReleases(false)` смягчает | — (отмена через ключи `produceState` корректна, `CancellationException` проходит через `playbackDataOrNull`) | мелочь | принято |
| 6 | корректность | `PlaybackScreen.kt:161` | `reliable = true` для файла из раздачи, чей состав не проверялся: при `nextEpisodeAutoPlay` отсчёт запустит переключение, а `requireExact` может дать `SwitchFailed «нет серии»` | Решение владельца/координатора: `reliable = false` либо оставить | мелочь (риск) | не исправлено |
| 7 | корректность | `PlaybackScreen.kt:731-751` | Подпись «Из этой же раздачи» для карточки из другой раздачи (известный дефект) | `NextEpisode.otherRelease` + `player_other_release` | важно | исправлено, коммит подписи |
| 8 | качество | `NextRelease.kt:15` | Файловый KDoc висит отдельно от функций (два KDoc подряд), нет перевода строки в конце файла | `//`-комментарий или убрать; newline | мелочь | не исправлено |
| 9 | качество | `PlaybackLibrary.kt:120` | Полное имя `app.plasmatv.tv.ui.details.autoPickContext` вместо import | import | мелочь | не исправлено |
| 10 | качество | `NextReleaseTest.kt:93-101` | Тест 5 («спецвыпуски») зелёный и без правила сезона 0: из С1Э10 нет следующего ни при каких условиях. Реально сезон 0 не проверен | Кейс: current С0Э2 или seasons {1, 0} при current С1Э10 с lastAired С1Э11 | мелочь | не исправлено |
| 11 | качество | `NextReleaseTest.kt` | Нет теста, что `pickNextRelease` применяет `preferSameVoice` поверх ранга AutoPick; нет кейса «исключение по `locator`»; нет «в found только текущая → null» | Добавить 3 теста | мелочь | не исправлено |
| 12 | качество | отчёт Qwen | Строка «git diff --stat: см. ниже» — ниже ничего нет | — | мелочь | — |

Проверка дублей (`docs/agents/shared-components.md`): `nextEpisode` и `autoPickContext` переиспользованы, `AutoPick.choose` не скопирован, `grep -n "fun nextEpisode" -r app-tv/src/main` → одна строка (`UpNext.kt:49`). Единственная повторяющаяся логика — сравнение «серия не позже lastAired» (`compareValuesBy`) продублировано из `upNextOf` (UpNext.kt:32); можно вынести общую функцию — мелочь.

## Как пишет Qwen

1. **Сильное — следование контракту буквально.** Три функции с точными сигнатурами, KDoc из задания, ровно 15 строк диффа в `PlaybackScreen.kt`, ветки `displaced/conflicting` не тронуты.
2. **Сильное — переиспользование.** `nextEpisode` и `autoPickContext` вызваны, не скопированы; проверил `grep` — одно определение.
3. **Сильное — честный отчёт.** Заявленное перепроверено: 15 строк диффа (1 удалённая + 14 добавленных), `grep` → одна строка, `NextReleaseTest` `tests="10" failures="0"`, `privacy: 0 hits`, links без ошибок. Мутации описаны с FAILED-строками. Дефект подписи сам назвал в «Рисках».
4. **Слабое — думает по контракту, а не по сценарию.** Контракт не сказал «проверь, что файл найден в составе» и «последняя серия файла» — Qwen не заметил, что `row == null` значит не только «конец раздачи» (находки 1, 2). Крайние случаи вне текста задания не искал.
5. **Слабое — неполная обработка ошибок.** `playbackDataOrNull` применён к поиску и скорости, но не к `loadCapabilities()` рядом (`PlaybackLibrary.kt:117`).
6. **Тесты:** 10 из 10 контрактных, мутации проверены — тесты ловят свои цели (поведение, не реализацию: проверяют результат функций). Но выбор данных ровно по заданию: тест 5 проходит бессмысленно, интеграции `pickNextRelease` + голос нет.
7. **Стиль:** аккуратные имена и комментарии (ru/en смешаны, как в кодовой базе), но мелкие огрехи оформления: «висящий» KDoc, нет `\n` в конце файла, FQ-имя вместо import.
8. **Итог:** хорош как исполнитель точного ТЗ с проверяемыми критериями; слеп к состояниям, которых ТЗ не называет (сбой загрузки, многосерийные файлы). Ревью по сценарию обязательно.

## Что исправлено (коммиты)

- `30c4a821` — fix(playback): автоподбор только если файл найден в раздаче; следующая от последней серии файла; `details()` первым; `loadCapabilities()` через `playbackDataOrNull`.
- Коммит подписи — `NextEpisode.otherRelease`; `player_other_release` (`values`: «Из другой раздачи · подобрана автоматически», `values-en`: «From another release · picked automatically»); `NextEpisodeCard` выбирает строку, стиль и разметка прежние; `docs/design/18-design-system.md` (карточка «Следующая серия»): дописан второй вариант подписи. Макет `player-next.html` не менялся (показывает вариант «этой же раздачи»).
- Коммит отчёта.

## Команды (2026-12-16, после исправлений)

| Команда | Код · время | Вывод |
| --- | --- | --- |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest :app-tv:lintDebug` | 0 · 1м 15с | `BUILD SUCCESSFUL in 1m 15s`; `TEST-…NextReleaseTest.xml`: `tests="10" skipped="0" failures="0" errors="0"` |
| `python3 tools/check-privacy.py` | 0 | `privacy: 0 hits` |
| `python3 docs/agents/check-links.py docs/05-tv-ux.md docs/11-decisions.md docs/design/18-design-system.md` | 0 | без битых ссылок |
| `grep -n "fun nextEpisode" -r app-tv/src/main` | 0 | `UpNext.kt:49` |

## Не проверено

Эмулятор/ТВ не запускались (запрет задачи); новые ветки `rows`/многосерийный файл юнит-тестами не покрыты (логика внутри `produceState` в Compose, вынос в чистую функцию — вне объёма). Подпись карточки — скриншотом не сверялась (→ координатор, эмулятор `tv34`).
