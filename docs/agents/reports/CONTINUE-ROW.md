# CONTINUE-ROW — действия из меню истории просмотра

Дата прогонов: 2026-12-17. Среда: JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Room 2.8.5, Compose BOM 2026.09.00, Node 24.15.0, pnpm 12.5.1. Эмулятор 37.2.13.0, AVD `tv34`, API 34, 1920 × 1080 px при 320 dpi. ADB 37.0.1.

## Приёмка

1. Локальные действия проходят в ряд сразу при совпадении остальных карточек. Старая выдача сохраняет сигнал действия. Вместе с посторонней заменой изменение ждёт ухода фокуса. При уходе с главной отложенные ряды истории применяются. Свидетельство — тесты `HomeRowHoldTest`, D-pad в `HistoryProbe`. Каталожный фид использует собственную политику.
2. «Сбросить прогресс» и «Убрать из ряда» используют `WatchHistory.removeFromHistory`. Удаляются позиции и запись из истории, отметки остаются. Покрыты меню из оболочки и поиска. Свидетельство — `TitleMenuTest`, `TitleMenuLanguageTest` и фаза `removal`.
3. Ручная отметка на текущем просмотре создаёт кандидат следующей серии через `WatchStates.markedWatched`. Главная, пульт и системный Watch Next применяют общий выбор `upNextOf`. Свидетельство — `UpNextTest`, `WatchNextSelectionTest` и фаза `continue-ui`. Сериал сохраняет фокус на той же карточке при переходе к следующей серии и обратно. Для фильма и сброса прогресса меню сначала переводит фокус на соседа. Если последняя карточка исчезает и соседей нет, фокус получает доступное действие в области контента.
4. «Сбросить просмотр» сериалов доступен по общему снимку позиций и отметок. Подтверждение через `DangerDialog`. Сброс атомарно записывает удаления позиций и отметок в существующий журнал синхронизации. Свидетельство — фаза `series-reset`: два сезона, файл без номера эпизода, соседний ID, другой профиль, избранное, дорожки, привязка к файлу, откат по ошибке удаления, обмен двух Room-реплик, старая и новая отметки. Ключи удалений адресные, по данным, известным устройству на момент сброса.

Код: `WatchHistory.kt`, `HistoryDatabase.kt`, `WatchStates.kt`, `UpNext.kt`, `HomeRowHold.kt`, `HomeScreen.kt`, `CatalogViewModels.kt`, `PosterCard.kt`, `TitleMenu.kt`, `PlasmaShell.kt`, `SearchScreen.kt`, `ContextMenu.kt`, `RemoteBackendImpl.kt`, `WatchNextUpdates.kt`, `WatchNextSelection.kt`, `WatchNextPublisher.kt`, `AppContainer.kt`, ресурсы RU/EN. Тесты: `HomeRowHoldTest.kt`, `TitleMenuTest.kt`, `TitleMenuLanguageTest.kt`, `UpNextTest.kt`, `WatchNextSelectionTest.kt`, `HistoryProbe.kt`. Правила обновлены в ДС 7.8 и 8.15, решениях владельца и реестре компонентов.

## Прогоны

| Команда | Выход | Время и ключевой вывод |
| --- | --- | --- |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*HomeRowHoldTest'` до правки | 1 | 39 с, `a user removal under focus lands immediately FAILED` |
| `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*HomeRowHoldTest' --tests '*TitleMenu*' --tests '*UpNextTest' --tests '*WatchNext*' :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` | 0 | 1 мин 13 с, `BUILD SUCCESSFUL` |
| `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0 | 2 мин 11 с, `BUILD SUCCESSFUL` на коммите `84c63082` |
| `adb -s emulator-5554 shell am instrument -w -e phase removal app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe` | 0 | 1,10 с, `removal ok` |
| `adb -s emulator-5554 shell am instrument -w -e phase series-reset app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe` | 0 | 1,71 с, `series-reset ok: seasons, rollback, two replicas, stale and fresh marks, profile and other data` |
| `adb -s emulator-5554 shell am instrument -w -e phase continue-ui -e lang ru-RU app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe` | 0 | 34,61 с, `continue-ui ru-RU`, включая подтверждение из «Истории» |
| `adb -s emulator-5554 shell am instrument -w -e phase continue-ui -e lang en-US app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.HistoryProbe` | 0 | 18,73 с, `continue-ui en-US`, включая подтверждение из «Истории» |
| `adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.NavigationProbe` | 0 | 11,64 с, `PASS (strict)` |
| `adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.MediaRowScrollProbe` | 0 | 11,83 с, `PASS`, вертикальная геометрия стабильна |
| `adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.PosterGeometryProbe` | 0 | 4,92 с, `PASS`, карточка не перекрывает соседа |
| `pnpm --dir remote-web test` | 0 | 11,37 с, 31 файл, 411 тестов |
| `python3 docs/agents/check-links.py docs/design/18-design-system.md docs/11-decisions.md docs/agents/shared-components.md docs/agents/reports/CONTINUE-ROW.md` | 0 | 0,03 с, ссылки доступны |
| `python3 tools/check-privacy.py` | 0 | 1,71 с, privacy: 0 hits |

Первый запуск пробы записал данные фикстуры в отладочное приложение существующего AVD. Повторные прогоны выполнялись на отдельном образе данных. Изолированный эмулятор остановлен после прогона. Он запускался с отдельным `-data`, `-no-snapshot` и недоступным HTTP-прокси. APK установлены с `adb -s emulator-5554 install -r` из `app-tv/build/outputs/apk/debug/app-tv-debug.apk` и `app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk`. При проверке учитывался текст результата instrumentation: код оболочки ADB может быть 0 и при провале сценария.

Дополнительные пробы запускались с тем же тестовым APK на изменённой сборке и на исходной `a26388df` из архива исходников. Сборка исходного APK командой `./gradlew --no-daemon :app-tv:assembleDebug` завершилась с выходом 0 за 1 мин 46 с.

| Команда | Результат |
| --- | --- |
| `adb -s emulator-5554 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.details.DetailsProbe` | ADB 0, instrumentation 0. `FAIL: seasons follow description` в обеих сборках, 11,48 и 11,44 с. |
| `adb -s emulator-5554 shell am instrument -w -e scenario new app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.WatchNextReviewProbe` | ADB 0, сценарий прерван сообщением `expired airing cache did not fetch the new episode` в обеих сборках, 13,42 и 13,47 с. |

## Мутации

Каждая правка вносилась отдельно и откатывалась после адресного JVM-прогона.

- `HomeRowHold`: отключить немедленное применение. `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*HomeRowHoldTest'` → 1 за 21,05 с. Упали три проверки удаления и устаревшей выдачи.
- `WatchStates.upNextSeeds`: игнорировать время отметки. `./gradlew --no-daemon :app-tv:testDebugUnitTest --tests '*UpNextTest'` → 1 за 24,64 с. Упала проверка старой отметки.
- `upNextOf`: перестать пропускать отмеченные серии. Та же команда → 1 за 16,10 с. Упала проверка перехода к первой неотмеченной серии.

## Скриншоты

- RU: [меню](continue-row/ru-RU-menu.png), [подтверждение](continue-row/ru-RU-dialog.png), [пустой ряд, фокус на «Повторить»](continue-row/ru-RU-empty.png).
- EN: [меню](continue-row/en-US-menu.png), [подтверждение](continue-row/en-US-dialog.png), [пустой ряд, фокус на Retry](continue-row/en-US-empty.png).

Ширина меню по границе панели — 560 px, 280 dp по ДС 8.15. Диалог — 880 px, 440 dp в нормативном диапазоне 440–460 dp. В [макете очистки истории](../../design/design/screens/dialog-clear-history.html) диалог 920 px, на 20 dp шире существующего `DangerDialog`. Длинное русское название видно целиком в диалоге. Заголовок меню укладывается в одну строку с многоточием, подписи действий помещаются целиком.

## Ограничения

- Поэлементная приёмка со стартом и окончанием видео, отметкой из детальной карточки, подтверждением из каталога и запуском предложенной серии с раздачи остаётся открытой. Проверки ряда проходили с локальным содержимым и сохранённым расписанием серий. Совпадение маршрута запуска с подписью карточки проверено по передаваемому `EpisodeRef`.
- Производительность UI: эмуляторные пробы фокуса и геометрии выше. Трасса Perfetto отсутствует.
- Читаемость с дивана, HDR/DV/AFR и декодирование — → A02, не проверено. Реальные облачные сервисы не использовались.
