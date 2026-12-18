# REV-A26-TAIL — ревью хвостов Watch Next

Дата: 2026-12-07. Ветка автора `contributor/a26-watch-next-tail`, ревизия `ea5330f`, база `f4a4d5a6304cac0f95d39145d2c67b9c2ce5a0d1` (`git merge-base HEAD main`). Контракт — задание ревью и [повторное ревью A26](REV-A26.md#повторное-ревью); отдельного `docs/agents/tasks/A26.md` нет. Отчёт автора: [A26-TAIL](../reports/A26-TAIL.md).

## Вердикт

**Merge:** F6 и N1–N3 подтверждены проверками; блокирующих дефектов в проверенном диффе не найдено.

## Критерии приёмки

| Пункт | Результат | Свидетельство |
| --- | --- | --- |
| F6: при неудачном обновлении решать по сохранённой копии и отметкам просмотра; без копии сохранять существующую NEW | выполнено | `app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt:66`, `:115`, `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt:196`; тест и tv34 `tail` |
| N1: повторять неудавшееся описание без задержки публикации | выполнено | `WatchNextUpdates.kt:91`, `:104`; тест и tv34 `tail` |
| N2: свежая копия без ожидания замка, обновления разных сериалов независимы | выполнено | `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt:49`, `:50`; JVM-тест |
| N3: порог CONTINUE 30 с, приоритет над NEW | выполнено | `app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextSelection.kt:11`, `:29`; тест граничных значений, tv34 на 45 с |

## Находки

Подтверждённых и вероятных находок нет. Проверены отмена при запросах, повторная проверка кеша под замком, очистка описаний при смене множества продолжений и сохранение строк при отсутствии копии.

## Прогоны

2026-12-07; Gradle 9.9.1, OpenJDK 21.0.13.1, AVD `tv34`, Android SDK `$ANDROID_HOME`. Время — настенное, код относится к указанной команде.

| Команда / проверка | Exit | Время | Результат |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 | 35 с | BUILD SUCCESSFUL; 201 задача: 93 выполнены, 108 из кеша |
| `./gradlew :app-tv:assembleDebugAndroidTest` | 0 | 2 с | BUILD SUCCESSFUL |
| `emulator -avd tv34 -read-only -no-snapshot-save -no-window -no-audio -port 5612` | — | — | загрузился, `sys.boot_completed=1` |
| `adb -s emulator-5612 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` | 0 | 4 с | Success |
| установка test APK, `pm clear`, `am instrument -w -e scenario tail app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.WatchNextReviewProbe` | 0 | 23 с | обе установки/очистка Success; результаты ниже |
| `adb -s emulator-5612 emu kill` | 0 | <1 с | OK; последующий `adb devices` пуст |
| `python3 docs/agents/check-links.py docs/10-roadmap.md docs/design/18-design-system.md docs/agents/reports/A26-TAIL.md` | 0 | <1 с | ошибок нет |

На tv34: фильм 45 с — CONTINUE через 106 мс; при зависшем каталоге строка опубликована без постера, после восстановления постер появился через 14017 мс без нового прогресса; серия 45 с — CONTINUE; копия двухдневной давности дала NEW через 107 мс, отметка серии просмотренной удалила NEW через 104 мс. Проверен системный TvProvider через зонд приложения, не интерфейс лаунчера.

Первая попытка общего прогона не запустила Gradle: `/usr/bin/time` отсутствует (exit 127); затем команда выполнена с измерением через `SECONDS`, как в таблице. `./gradlew --stop` не выполнялся.

## Мутации

Каждая отдельно, команда `./gradlew :app-tv:testDebugUnitTest --tests '<класс>'`; исходные файлы восстановлены, `git diff --exit-code` — 0. Все четыре падения именно тестовые, не ошибки компиляции.

| Мутация | Exit / время | Результат |
| --- | --- | --- |
| N1: выход из цикла после первой попытки | 1 / 15 с | поймана `WatchNextUpdatesTest > N1 a failed description is requested again and then published` |
| N2: один общий ключ замка для всех сериалов | 1 / 7 с | поймана `SeriesAiringCacheTest > N2 a hanging refresh delays no other series` |
| N3: порог снова 60 с | 1 / 4 с | поймана `WatchNextSelectionTest > N3 a viewing from the continue threshold is a continuation and hides NEW` |
| F6: чтение сохранённой копии всегда возвращает null | 1 / 3 с | поймана `WatchNextUpdatesTest > F6 a failed refresh decides by the older copy with watched marks and the 28 day window` |

## Визуальная проверка

Дифф не меняет экран или макет. Вид лаунчера и арта → A02, не проверено.

## Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| Общий прогон тестов, сборки и lint успешен | подтверждён собственным прогоном; точное число результатов автора повторно не подсчитывалось |
| `tail`: восстановление описания, CONTINUE на 45 с, F6 при недоступном каталоге | подтверждено независимым прогоном tv34 с близкими временами |
| Тесты F6 и N1–N3 ловят свои изменения | подтверждено четырьмя отдельными мутациями |
| N2 проверен только JVM | собственная проверка N2 также только JVM |

## Вопросы и вне объёма

Новых вопросов и находок вне объёма нет. Правило F2 по-прежнему ожидает подтверждения владельца, как отмечено в предыдущем ревью.

## Не проверено

Остальные сценарии зонда автора и реальный TMDB повторно не запускались; часовой таймер по настенным часам не ожидался. Google TV launcher, внешний вид арта и нажатие на строку, физический ТВ → A02, не проверено. Предсуществующие неотслеживаемые `node_modules/`, `package.json`, `pnpm-lock.yaml` не изменялись.
