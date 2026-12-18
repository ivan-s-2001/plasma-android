# FIX-A26 — Watch Next

2026-12-07 · `contributor/w12-a26` · [REV-A26](../reviews/REV-A26.md). Слияние `git merge main` прошло без конфликтов, merge-коммит `f631044` включает `main` `4aea97d`.

## Изменения

| Пункт | Что изменилось | Коммит |
| --- | --- | --- |
| F1 | Новая позиция и удаление CONTINUE публикуются независимо от получения данных каталога. Для избранного действуют четыре параллельных запроса, 4 с на запрос и 12 с на цикл. Следующий цикл начинает с серий, до которых не дошла предыдущая проверка. Записи истории сетевой цикл не перезапускают. | `e529084` |
| F2 | Избранный сериал с вышедшей непросмотренной серией публикуется как NEW после досмотра предыдущих серий. При наличии незавершённого просмотра у того же сериала приоритет у CONTINUE. | `c40bbae` |
| F3 | Из лимита в 10 строк сначала выделяются места всем подходящим CONTINUE. Оставшиеся места сначала получают ранее опубликованные NEW, которые требуется сохранить офлайн, затем новые кандидаты. | `d7eecd5` |
| F4 | Офлайн можно сохранить только существующую строку типа NEW. Строка CONTINUE удаляется после удаления позиции из истории, даже когда каталог недоступен. | `9d10d69` |
| F5 | Источник для обновления `SeriesAiringCache` обращается к провайдеру напрямую. Один путь загрузки обслуживает Watch Next, домашний ряд и пульт телефона, чтобы кеш каталога не продлевал TTL устаревшим ответом. Одновременные читатели одной серии используют один успешный запрос. | `d95102f`, `4acd1cd` |
| F7 | JVM-тесты подписок и отбора проверяют зависший каталог, ошибки, отсутствие истории, досмотр, приоритет CONTINUE, watched-отметки, избранное и лимит. Зонд дополнен проверками реального `AppContainer` и системного TvProvider. | `203c78f` |

## Проверки

Стенд включал JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Coroutines 1.11.0, Room 2.8.5, OkHttp 5.5.1, компиляция с Android SDK 37.0. Эмулятор 37.2.13.0, ADB 37.0.0p1, AVD `tv34` API 34 x86, debug без AOT.

Перед запуском `adb devices` показал общий `emulator-5602` с AVD `tv34`. Для порта 5604 использована отдельная копия конфигурации `tv34` и чистый userdata. Первая попытка в `/tmp` завершилась с кодом 1 из-за места под userdata. Повторный запуск из отдельного каталога на диске загрузился за 26,2 с. Команда `ANDROID_AVD_HOME=<отдельный каталог> "$ANDROID_HOME/emulator/emulator" -avd tv34 -read-only -no-snapshot -no-window -no-audio -port 5604`.

| Проверка | Код выхода | Время | Вывод |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` на `4acd1cd` | 0 | 103,64 с | 835 результатов JVM, 4 пропуска, 0 падений. APK собран, lint — 0 ошибок, 36 предупреждений и 1 подсказка. |
| Та же команда после отката мутаций | 0 | 1,39 с | `BUILD SUCCESSFUL`, использован кеш. |
| `./gradlew :app-tv:assembleDebugAndroidTest` после слияния / после отката мутаций | 0 / 0 | 20,05 / 1,44 с | `BUILD SUCCESSFUL`. |
| `adb -s emulator-5604 install -r <APK>`, приложение и зонд | 0 / 0 | 3,40 / 0,80 с | `Success` для обоих APK. |
| `WatchNextProbe`, `ProfilesProbe -e watchNext 1` | 0 / 0 | 1,40 / 2,85 с | Оба зонда сообщили `OK`. |
| `WatchNextReviewProbe -e scenario full` | 0 | 0,97 с | Из 10 ранее сохранённых NEW одна уступила место CONTINUE. Итог — 10 строк, фильм присутствует. |
| `WatchNextReviewProbe -e scenario new` | 0 | 3,97 с | NEW без истории за 209 мс, удаление из избранного за 104 мс. После истечения кеша запросы сериала 101 выросли с 2 до 3, появилась S1E3. После досмотра S1E1 осталась NEW, а при незавершённой S1E3 у сериала была одна строка CONTINUE. |
| `WatchNextReviewProbe -e scenario stale` ×4 | 0 | 17,12–17,70 с | Во всех четырёх прогонах через 15 с после удаления из истории `rows=[] continueEntries=0`. |
| `WatchNextReviewProbe -e scenario profile` | 0 | 2,55 с | Смена профиля очистила строки за 103 мс, возврат восстановил за 103 мс. Досмотр удалил строку за 107 мс. У фильма `pos=120000 dur=1000000`, URI `intent://title/tmdb%3Amovie%3A700#Intent;scheme=plasma;…`. |
| `WatchNextReviewProbe -e scenario seed` → `am force-stop` → `restarted` | 0 | 3,26 + 0,02 + 10,68 с | При недоступном каталоге сохранилась `tmdb:tv:801 NEW`. |
| `WatchNextReviewProbe -e scenario slow` | 0 | 79,26 с | При 8 избранных и зависшем каталоге CONTINUE появился через 106 мс. Пять сохранений с интервалом 15 с опубликованы за 110, 105, 104, 105 и 105 мс. Досмотренная строка исчезла за 105 мс. |
| `adb -s emulator-5604 shell content query --uri content://android.media.tv/watch_next_program` | 0 | 1,15 с | `No result found.` Из самого приложения строки видны. |
| `adb -s emulator-5604 emu kill` | 0 | <0,01 с | `OK: killing emulator, bye bye`. |

Зонды запущены через `adb -s emulator-5604 shell am instrument -w -r [аргументы -e] app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.<Зонд>`. Перед каждым самостоятельным сценарием выполнена `adb -s emulator-5604 shell pm clear app.plasmatv.tv.debug`. При `restarted` данные сохранялись. Все 12 прогонов на рабочей сборке вернули `INSTRUMENTATION_CODE: -1`. Первый запуск без `-r` подтвердил поведение по выводу зондов. Для проверки итогового статуса выполнен повтор с `-r`. Gradle `--stop` не запускался.

## Мутации

Для каждой мутации использована `./gradlew :app-tv:testDebugUnitTest`. M2–M7 дополнительно собраны командой `./gradlew :app-tv:assembleDebug` и проверены авторским `WatchNextProbe` на `tv34`. Для инструментальных проверок код `adb` равен 0, статус самого зонда берётся из `INSTRUMENTATION_CODE` (`-1` — успех, `0` — ошибка утверждения). Удаление старого запрета для ранее начатого сериала предусмотрено F2. В M5 снят действующий фильтр незавершённого просмотра.

| Мутация | Код выхода и время JVM | Как выявлена | Авторский зонд |
| --- | --- | --- | --- |
| M1 · игнорируется `allowStale` | 1 · 9,03 с | `watch next refresh failure is observable even with an old copy` | — |
| M2 · сняты лимиты CONTINUE и NEW | 1 · 5,82 с | `both new entries and continuations obey the limit` | 0 · 0,70 с |
| M3 · офлайн-сохранение отключено | 1 · 5,52 с | `continuations displace existing new rows when the provider is full`, `an offline favorite can retain only a NEW provider row` | 0 · 0,72 с |
| M4 · NEW записывается как CONTINUE | 0 · 6,18 с | JVM прошла. Тип проверен чтением поля из TvProvider. | 0 · 0,70 с |
| M5 · снят приоритет незавершённого просмотра | 1 · 5,98 с | `a new episode follows a finished episode but yields to an unfinished viewing` | −1 · 0,76 с |
| M6 · завершившийся ошибкой запрос не ведёт к сохранению NEW | 1 · 5,72 с | `failed favorites are preserved only while still eligible`, `local progress publishes while catalog calls occupy their full time budget` | −1 · 0,75 с |
| M7 · список избранных сериалов пуст | 1 · 5,72 с | Три теста `WatchNextUpdatesTest` | −1 · 0,76 с |

Отдельная проверка F5 вернула Watch Next к кешированному `catalog().details`. Сборка прошла за 5,87 с. На прогретом кеше зонд `new` не увидел S1E3 и завершился со статусом 0 за 12,83 с. После восстановления источников повторно собраны APK, JVM-тесты и lint.

## Что осталось

- Правило F2 реализовано по указанию координатора. Подтверждение владельца ожидается.
- F6 (P3) из [ревью](../reviews/REV-A26.md) остаётся открытым. Если обновление недоступно, Watch Next сохраняет ранее опубликованный NEW. Использование просроченной локальной копии для восстановления NEW после очистки провайдера и пересчёта по watched-отметкам офлайн требует отдельной правки.
- Реальный TMDB, срабатывание часового таймера по настенным часам и кадровые замеры на ТВ не проверялись. На API 34 проверены значения deep link и чтение строк из приложения.
- → A02, не проверено: лаунчер Google TV на физическом ТВ, отображение арта и открытие карточки нажатием на строку лаунчера.

## Изменённые файлы

- Публикация, отбор и обновление Watch Next. [WatchNextPublisher.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextPublisher.kt), [WatchNextSelection.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextSelection.kt), [WatchNextUpdates.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt).
- Компоновка и обновление кеша серий. [AppContainer.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt), [SeriesAiringCache.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt), [CatalogViewModels.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt), [RemoteBackendImpl.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt).
- Регрессии. [WatchNextUpdatesTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdatesTest.kt), [WatchNextSelectionTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/profile/WatchNextSelectionTest.kt), [SeriesAiringCacheTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCacheTest.kt), [WatchNextReviewProbe.kt](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/WatchNextReviewProbe.kt).
- Требования A26. [Дорожная карта](../../10-roadmap.md), [дизайн-система](../../design/18-design-system.md#14-требования-платформы-android-tv-не-экраны-но-часть-ощущения-родного-приложения).
