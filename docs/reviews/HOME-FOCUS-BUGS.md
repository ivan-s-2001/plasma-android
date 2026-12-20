# 216. Фокус на главной

Дата проверки — 2026-12-21, время по часам хоста. Сборка debug 1.1.3, JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Compose UI 1.12.1. Эмулятор Android TV `tv34`, Android 14 / API 34, 1920 × 1080 при 320 dpi, Android Emulator 37.2.13.0, ADB 37.0.1, SwiftShader.

## Что изменилось

1. **Готовые рекомендации под фокусом.** Экран удерживал плашку, пока стоял флаг `syncBlockFocused`. Одновременно `HomeRowHold` удерживал новый состав ряда, хотя пользователь видел плашку вместо карточек. Теперь непустой результат публикуется под ней. Завершение синхронизации может опередить первый расчёт рекомендаций. Экран ждёт готовый результат, подготавливает первую карточку и переводит фокус до удаления плашки. Смена видимых карточек под фокусом по-прежнему откладывается. [Экран](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt), [политика публикации](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeRowHold.kt), [модель экрана](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt), [готовность расчёта](../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt).
2. **Первый вход в ряд и возврат.** Без сохранённой карточки восстановитель отдавал решение геометрическому поиску. У `MediaRow` появилась явная цель. Для нового ряда это первая карточка, для посещённого — запомненная по ID карточка, пока она есть в выдаче. Ряды каталога, «Продолжить просмотр» и «Рекомендуем вам» используют тот же компонент. Стрелки с плашки входят в соседние ряды по тому же правилу. [MediaRow](../../ui/design/src/main/kotlin/app/plasmatv/design/MediaRow.kt), [главная](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt).
3. **Проверки.** `HomeFocusProbe` выводит production-композицию главной в debug-активности, подаёт искусственные ряды через `HomeRowHold`, посылает события D-pad и считывает действительный фокус Compose и координаты. Сценарий завершает синхронизацию отдельно от расчёта. Затем он проверяет поздний результат под фокусом и обновление в другом ряду. [Проба](../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/home/HomeFocusProbe.kt), [регистрация](../../app-tv/src/androidTest/AndroidManifest.xml), [debug-активность](../../app-tv/src/debug/AndroidManifest.xml), [JUnit политики рядов](../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/home/HomeRowHoldTest.kt), [JUnit рекомендаций](../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsCatchUpTest.kt).

Правила синхронизированы с [навигацией](../25-navigation.md) и [ДС 7.8](../design/18-design-system.md). Решение о замене плашки только после ухода фокуса заменено по контракту задачи 216.

## Эмулятор

`adb devices` перед запуском, exit 0, список пуст. Запущен один экземпляр `tv34`. Установка и проверки адресованы `emulator-5568`.

```sh
"$ANDROID_HOME/emulator/emulator" -avd tv34 -port 5568 -no-window -no-audio -no-snapshot -gpu swiftshader_indirect
adb -s emulator-5568 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk
adb -s emulator-5568 install -r app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk
adb -s emulator-5568 shell am instrument -w -e scenario sync app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.home.HomeFocusProbe
```

Для остальных вызовов меняется только значение `scenario`. ADB возвращает exit 0 независимо от результата этой instrumentation. `INSTRUMENTATION_CODE: -1` и `PASS` означают успех, `INSTRUMENTATION_CODE: 0` и `FAIL` — упавшую проверку.

| Прогон | Время запуска | Длительность | Результат |
| --- | --- | ---: | --- |
| Исходный `sync` | 02:39:59 | 8,33 с | exit 0, FAIL. Новые карточки опубликованы, фокус остался на плашке |
| Исходный `down` | 02:40:08 | 10,70 с | exit 0, FAIL. Фокус на 103 вместо 100 |
| Исходный `up` | 02:40:18 | 7,91 с | exit 0, проверка остановилась при подготовке карточки 302 |
| Исходный `plate-down` | 02:40:26 | 22,44 с | exit 0, PASS в исходной пробе. Стабильное воспроизведение ниже с ожиданием раскладки и сигналами фокуса Compose |
| Исходный `plate-up` | 02:40:49 | 8,72 с | exit 0, FAIL. Фокус на 203 вместо 200 |
| Без заданной первой цели, `down` | 02:55:45 | 9,86 с | exit 0, FAIL. 103 вместо 100 |
| Без заданной первой цели, `up` | 02:55:55 | 9,89 с | exit 0, FAIL. 203 вместо 200 |
| Без заданной первой цели, `plate-down` | 02:56:05 | 7,92 с | exit 0, FAIL. 303 вместо 300 |
| Без заданной первой цели, `plate-up` | 02:56:13 | 8,01 с | exit 0, FAIL. 203 вместо 200 |
| Без передачи фокуса, `sync` | 02:56:30, начало сборки | 7,88 с | exit 0, FAIL. Плашка сохранила фокус после готовности результата |
| Итоговый `sync` | 02:58:03 | 6,00 с | exit 0, PASS. Результат под плашкой, тот же вертикальный отступ, позднее обновление соседнего ряда без перехвата фокуса |
| Итоговый `down` | 02:58:09 | 6,27 с | exit 0, PASS. 100, затем 300 в каталоге, возврат на 101 |
| Итоговый `up` | 02:58:15 | 4,77 с | exit 0, PASS. 200 в «Продолжить просмотр» |
| Итоговый `plate-down` | 02:58:20 | 3,80 с | exit 0, PASS. 300 при первом входе и 301 при возврате |
| Итоговый `plate-up` | 02:58:24 | 3,74 с | exit 0, PASS. 200 при первом входе и 201 при возврате |
| Повтор `plate-down` со снимком после прокрутки | 02:59:07 | 3,92 с | exit 0, PASS |
| Повтор `plate-up` со снимком после прокрутки | 02:59:11 | 3,93 с | exit 0, PASS |

При пробной установке только первой цели повторный вход вернул фокус на первую карточку вместо второй. В окончательной правке цель учитывает запомненный ID. Отключение исключения для непустого результата под плашкой дало один ожидаемый FAIL из 18 тестов в `./gradlew :app-tv:testDebugUnitTest --tests '*HomeRowHoldTest'`, exit 1, 31 с, запуск 02:42:22. Упал `new cards replace a focused placeholder in place`. Все временные правки для проверок удалены.

Дополнительные прогоны выполнены командой `adb -s emulator-5568 shell am instrument -w -e mode strict app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.<Probe>`.

| Probe | Время запуска | Длительность | Результат |
| --- | --- | ---: | --- |
| `NavigationProbe` | 02:58:28 | 10,87 с | exit 0, PASS. Края ряда, восстановление, меню, модальный слой |
| `MediaRowScrollProbe` | 02:58:39 | 11,69 с | exit 0, PASS. Плавная прокрутка и разворот, края ряда, стабильная высота |
| `PosterGeometryProbe` | 02:58:50 | 5,29 с | exit 0, PASS. Рамка помещается в узкой и раскрытой карточке |

## Сборка и проверки

Команда полного прогона — `./gradlew test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug`.

| Запуск | Длительность | Код выхода и вывод |
| --- | ---: | --- |
| 02:51:35 | 106,85 с | 1. Один FAIL из 1428 JVM-тестов приложения. `PlasmaSyncControllerTest.data on both sides is not touched until confirmed` завершился с `SyncFailure: TIMEOUT` |
| 02:56:56 | 74,79 с | 0. `BUILD SUCCESSFUL`, все четыре цели выполнены. Тот же тест синхронизации прошёл при повторе |
| 02:58:49 | 11,92 с | 0. `BUILD SUCCESSFUL` после уточнения момента снимка в пробе |

- `python3 docs/agents/check-links.py docs/25-navigation.md docs/design/18-design-system.md docs/reviews/HOME-FOCUS-BUGS.md` — 02:59:46, 0,04 с, exit 0.
- `python3 tools/check-i18n-literals.py` — 02:59:46, 0,08 с, exit 0.
- `git diff --check` — 02:59:46, exit 0.
- `adb -s emulator-5568 emu kill` — 02:59:46, 0,11 с, exit 0, `OK: killing emulator`.
- `python3 tools/check-privacy.py` — 03:00:21, 1,29 с, exit 0, `privacy: 0 hits`. В первом прогоне шаблон совпал с обозначением часового пояса в отчёте. Проверка повторена последней командой проверки после фиксации результатов.

## Скриншоты и геометрия

- Плашка с фокусом [до готовности](HOME-FOCUS-BUGS/after-sync-placeholder.png), [после готовности при выключенной передаче фокуса](HOME-FOCUS-BUGS/before-sync-late.png), [рекомендации сразу после передачи](HOME-FOCUS-BUGS/after-sync-ready.png), [соседний ряд](HOME-FOCUS-BUGS/after-sync-down.png), [возврат](HOME-FOCUS-BUGS/after-sync-return.png), [«Первому игроку приготовиться»](HOME-FOCUS-BUGS/after-sync-long-title.png).
- С раскрытой карточки вниз и вверх. До правки [вниз](HOME-FOCUS-BUGS/before-down-first.png), [вверх](HOME-FOCUS-BUGS/before-up-first.png). После правки [исходная карточка вниз](HOME-FOCUS-BUGS/after-down-expanded.png), [первый вход вниз](HOME-FOCUS-BUGS/after-down-first.png), [каталог](HOME-FOCUS-BUGS/after-down-catalog.png), [запомненная карточка](HOME-FOCUS-BUGS/after-down-remembered.png), [исходная карточка вверх](HOME-FOCUS-BUGS/after-up-expanded.png), [первый вход вверх](HOME-FOCUS-BUGS/after-up-first.png).
- С плашки вниз. [Плашка](HOME-FOCUS-BUGS/after-plate-down-placeholder.png), [четвёртая при выключенной цели](HOME-FOCUS-BUGS/before-plate-down-first.png), [первая](HOME-FOCUS-BUGS/after-plate-down-first.png), [возврат на вторую](HOME-FOCUS-BUGS/after-plate-down-remembered.png).
- С плашки вверх. [Плашка](HOME-FOCUS-BUGS/after-plate-up-placeholder.png), [четвёртая при выключенной цели](HOME-FOCUS-BUGS/before-plate-up-first.png), [первая](HOME-FOCUS-BUGS/after-plate-up-first.png), [возврат на вторую](HOME-FOCUS-BUGS/after-plate-up-remembered.png).

PNG уменьшены до 960 × 540. Размеры плашки при 2 px/dp — 800 × 168 dp, отступы 112 и 48 dp, как в ДС 7.8. Верх плашки и первой карточки сравнивается в пробе с допуском ±4 dp. У [исторического HTML-макета](../design/design/screens/sync-indicator-home.html) те же боковые отступы и высота плашки 260 px при масштабе 2×. Разница высоты с действующей ДС и исходной Android-сборкой составляет 38 dp. Длинное название занимает две строки в превью, подпись раскрытой карточки и рамка видны целиком.

## Границы

Аппаратный Google TV, 4K HDR, читаемость с дивана, GPU и PSS → A02, не проверено. Поздние рекомендации проверены с искусственными данными, интеграция с облачными аккаунтами в этот прогон не входила.
