# AUTOPICK-QUALITY

Дата проверки — 2026-12-18. Коммиты реализации — `a256af82`, `cc30fc7b`, `92844bbb`, `724dcec2`, `4ffe8b03`.

## Приёмка по контракту

1. **Несколько разрешений.** В [настройках ТВ](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/AutoPickPage.kt) и [мастере](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileOnboarding.kt) OK переключает чип, а «Любое» очищает набор. Мастер сохраняет SD при переключении остальных вариантов. [Настройки профиля](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/SettingsRepository.kt) читают прежние строки и новые массивы. [Тест настроек](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/AutoPickSettingsTest.kt) проверяет повреждённые и будущие значения, запись ТВ и двусторонний обмен пакетами между двумя локальными экземплярами SyncCore. [Тест телефона](../../../app-tv/src/test/kotlin/app/plasmatv/tv/remote/settings/RemoteSettingsTest.kt) проверяет схему PROFILE/list, сортировку записи и пустой массив через `settings.update`. Веб-тест отдельно проверяет сохранение пустого значения в JSON.
2. **Ступени и ближайшая причина.** [AutoPick](../../../core/model/src/main/kotlin/app/plasmatv/core/model/source/AutoPick.kt) проверяет выбранный набор одним ярусом, затем отдельные невыбранные разрешения ниже максимального. Каждая ступень требует подходящих сезона, серии, возможностей ТВ, озвучки и сидов. Внутри одного разрешения сохраняется прежний компаратор. Следующая серия, плеер и список раздач используют ту же логику. Тексты несовпадения разрешения и озвучки доступны на русском и английском.
3. **Апскейл.** [Разбор заголовка](../../../core/model/src/main/kotlin/app/plasmatv/core/model/source/TitleAttributes.kt) отмечает явные признаки. Подозрительный 4K определяется по уникальным хешам нужной серии до фильтров, признакам HDR и диска и году сезона или тайтла. Подписанные и подозрительные раздачи проверяются после обычных ступеней. При ручном выборе они остаются доступны. [Тест следующей серии](../../../app-tv/src/test/kotlin/app/plasmatv/tv/playback/NextReleaseTest.kt) проверяет, что совпадение студии не поднимает апскейл. Для следующей серии приоритет той же озвучки действует внутри наивысшего разрешения, прошедшего отбор, а текущая раздача учитывается при подсчёте редких 4K.
4. **Спецификации.** Обновлены [решения](../../11-decisions.md), [дизайн-система](../../design/18-design-system.md#810-смотреть--автовыбор-раздачи), [контракт синхронизации](../../22-sync-contract.md) и [протокол телефона](../../15-phone-remote.md).

## Команды и результаты

| Начало | Команда | Код, время, результат |
| --- | --- | --- |
| 03:37:08 | `./gradlew --no-daemon :core:model:test --tests '*AutoPickTest'` до правки | 1, 14,34 с. Упал регрессионный тест выбора обычной 1080p вместо подписанного 4K. |
| 03:38:05 | `./gradlew --no-daemon :core:model:test` после реализации | 0, 13,09 с. `BUILD SUCCESSFUL`. |
| 03:41:45 | `./gradlew --no-daemon :core:model:test :app-tv:testDebugUnitTest --tests '*AutoPickSettingsTest' --tests '*RemoteSettingsTest' --tests '*WatchPickTest' --tests '*NextReleaseTest'` | 0, 24,87 с. `BUILD SUCCESSFUL`. |
| 03:43:44 | `pnpm --dir remote-web test` | 0, 11,74 с. 31 файл, 412 тестов. |
| 03:43:57 | `pnpm --dir remote-web build` | 0, 0,63 с. Vite собрал 133 модуля. |
| 03:50:59 | `python3 tools/check-privacy.py` | 0, 9,04 с. `privacy: 0 hits`. |
| 03:53:42 | `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 143. Оболочка завершилась во время локального `:providers:sync:google-drive:test`. JVM-тесты приложения, обе сборки и lint к этому моменту завершились. |
| 03:55:00 | `./gradlew --no-daemon :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0. `BUILD SUCCESSFUL in 45s`, включая финальное ожидание кадра в пробе. |
| 03:55:47 | `adb -s emulator-5554 shell am instrument -w -e language ru-RU app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.details.AutoPickQualityProbe` | 0, 2,75 с. `INSTRUMENTATION_CODE: -1`, «Подобрано: 1080p». |
| 03:55:49 | Та же команда с `-e language en-US` | 0, 2,62 с. `INSTRUMENTATION_CODE: -1`, «Picked: 1080p». |
| 03:57:03 | `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0, 12 мин 41,62 с. `BUILD SUCCESSFUL`. Продуктовая симуляция B2 прошла 10 000 сидов, 520,84 с внутри теста. Модели B и B2 также прошли по 10 000 сидов. |
| 04:06:19 | `./gradlew --no-daemon :core:model:test --tests '*AutoPickTest'` | 0, 8,69 с. Включён отдельный тест обычной SDR WEB-DL раздачи сезона «Во все тяжкие» при трёх уникальных 4K. |
| 04:09:50 | Та же полная команда на `4ffe8b03` | 0, 4,59 с. 255 задач, три выполнены, 252 актуальны, включая симуляцию. Повторно выполнен `:core:model:test`. |

Первые два полных прогона после промежуточных коммитов отменены после запуска более нового прогона. Оба завершились с кодом 130 (8 мин 24 с и 4 мин 47 с). Ранний полный прогон до дополнительных тестов и локализации завершился с кодом 0 за 3 мин 15 с. В итоговых JUnit XML 1 364 теста приложения и 96 тестов `:core:model` без падений. Отчёт lint содержит 58 предупреждений без ошибок. `generateLicenseNotices` был актуален, ошибки разрешения POM не было. Первая версия инструментальной пробы не дождалась появления строки. Следующий прогон увидел строку в дереве доступности, но захватил предыдущий кадр. Проба теперь ждёт видимого действия, строки и отправки кадра. Оба финальных скриншота просмотрены.

## Мутации

Каждая из 25 мутаций запущена отдельно командой `./gradlew :core:model:test --tests '*AutoPickTest' --tests '*TitleAttributeParserTest'`. Все дали код 1 и падение утверждения. После каждой исходник восстановлен. Серии начались в 03:42:56 и 03:48:24. Отдельные прогоны заняли 1,2–11,6 с.

| Мутация | Проверка, которая её обнаружила |
| --- | --- |
| Исключить выбранные разрешения или перевернуть сортировку по разрешению | `eligible chosen resolutions share a tier and missing ones descend one rung at a time` |
| Разрешить подъём, начать спуск снизу, подставить выбранное разрешение вместо неизвестного | `eligible chosen resolutions share a tier and missing ones descend one rung at a time`, `higher and unknown resolutions do not qualify, other qualities are named` |
| Пропустить фильтр ТВ, сезона, серии, озвучки или сидов и заменить ближайшую причину последней | `descent keeps every hard filter and reports the closest failed tier` |
| Сузить явный маркер или переставить апскейлы перед обычными | `only explicit upscale markers are recognized`, `4K falls back when the only 4K is explicitly upscaled` |
| Считать подписанные, считать дубли хешей, использовать строгую границу в два, считать другие сезоны или серии, считать после фильтра озвучки или сидов | `old rare 4K counts unique hashes for the episode before voice and seeder checks` |
| Подозревать 2015-й или неизвестный год | `old rare 4K counts unique hashes for the episode before voice and seeder checks` |
| Подозревать SDR любого разрешения, игнорировать HDR в заголовке, HDR провайдера или признак диска | `disc and HDR protect rare old 4K but not signed upscales` |

## Эмулятор tv34

Android 14 (API 34), 1920 × 1080, 320 dpi. Перед запуском проверены `adb devices -l` и список AVD. Тесты шли на копии `tv34` с `-read-only -no-snapshot`. Установлены debug и androidTest APK. Подготовка запуска на подставном фильме использует производственные `WatchPickSearch` и `PreparingView`. Ответ поиска задан пробой, запуск торрентной сессии в ней не нужен.

| Проверка | Результат |
| --- | --- |
| Мастер, шаг 5, D-pad | OK на 1080p снимает последний выбор и включает «Любое», фокус остаётся на 1080p. OK на 4K и 1080p добавляет оба. OK на «Любое» очищает оба с сохранением фокуса. После завершения мастера сводка показывает 4K и 1080p. [RU](AUTOPICK-QUALITY/onboarding-ru.png), [EN](AUTOPICK-QUALITY/onboarding-en.png). |
| Страница автовыбора, D-pad | Четыре варианта можно отметить одновременно. OK на «Любое» очищает их. Выбор одного SD и повторный OK на этом же чипе возвращают «Любое». Сводка после снятия показывает `On · any quality · Dub, Voice-over`. [RU](AUTOPICK-QUALITY/settings-ru.png), [EN](AUTOPICK-QUALITY/settings-en.png). |
| Сводка после холодного запуска | `am force-stop` и `am start -W` подтвердили холодный запуск. Все четыре разрешения сохранились. Дерево доступности и скриншоты показывают одну строку шириной 563 px в RU и 527 px в EN. До правого края текстовой области остаётся 213 px и 249 px соответственно. [RU](AUTOPICK-QUALITY/summary-ru.png), [EN](AUTOPICK-QUALITY/summary-en.png). |
| «Смотреть» | При выбранном 4K возвращается обычная 1080p-раздача. Строка подготовки показывает фактическое разрешение рядом с озвучкой, размером и сидами. [RU](AUTOPICK-QUALITY/autopick-watch-ru-RU.png), [EN](AUTOPICK-QUALITY/autopick-watch-en-US.png). |

Сверка с HTML при 1920 × 1080 через Chrome: [мастер](../../design/design/screens/onb-5-prefs.html), [страница автовыбора](../../design/design/screens/settings-autopick.html), [сводка](../../design/design/screens/settings-player.html), [стадия подбора](../../design/design/screens/watch-auto.html). Цвет выбора, порядок и одна строка чипов совпадают с актуальной ДС. В мастере верх границы чипа 4K отличается примерно на 1,5 dp. Страница настроек расходится с HTML по верхней границе ряда качества примерно на 8 dp, а список озвучек и состав левого меню различаются. HTML показывает прежний набор чипов и отдельный блок студий. Допуск ±4 dp для всей страницы не подтверждён. Длинное русское название на заставке сокращается многоточием на второй строке. Строка «Подобрано» видна целиком.

## Ограничения и файлы

- Реальные облака и физический ТВ в проверках не использовались. Аппаратное декодирование, HDR/DV и читаемость с дивана → A02, не проверено. Обмен настройки проверен на двух локальных SyncCore. Отдельный прогон двух эмуляторов с сервером синхронизации не выполнялся.
- Совместимость чтения проверена при обновлении ТВ со старой строки. Старые сборки, которые умеют читать только строку, потребуют обновления после получения списка. Подбор подозрительного 4K остаётся эвристикой при неполной выдаче поискового провайдера.
- Затронуты `core/model` (выбор и парсер), `app-tv` (профиль, онбординг, настройки, следующий эпизод, плеер и список, пульт, ресурсы и тесты), `remote-web` (mock и тест формы), четыре спецификации и данный отчёт со скриншотами. Полный перечень исходных файлов даёт `git diff --name-only a256af82^ 724dcec2`.
- Версии инструментов: JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Compose BOM 2026.09.00, Android SDK platform 37.0, Emulator 37.2.13.0, Node 24.15.0, pnpm 12.5.1, встроенный движок 0.1.9-plasma.1.
