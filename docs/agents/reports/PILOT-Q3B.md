# PILOT-Q3B — «Параметры TorrServer»: иконки, тест фокуса, прогон на tv34

Дата: 2026-12-08. Ветка `contributor/pq1-torrserver-settings`. Задача: иконки экрана «Параметры TorrServer» по макету, тест фокуса D-pad, прогон на эмуляторе tv34, отчёт; затем два исправления по визуальной сверке (раздел «Исправления по сверке»); затем исправления по ревью REV-PQ1 (раздел «Исправления по REV-PQ1»). Коммиты: `25e48fc` (иконки), `9ea1fbf` (проба), `d00fec1` (фикс возврата фокуса), `ffc2295` (проба — финальные правки), `854bdb8` (исправление 1 — иконки строк), `4a99da5` (исправление 2 — двухстрочный заголовок + проба), `5bb949e` (REV-PQ1 P0), `c035dce` (REV-PQ1 P1-1), `929f011` (REV-PQ1 P1-2), `697c8f6` (REV-PQ1 P1-3), `1d75815` (REV-PQ1 P2), коммит отчёта (этот файл + скриншоты). Пуша не было.

## Шаг 1 — иконки по макету (коммит `25e48fc`)

Источник контуров — макет `docs/design/design/screens/settings-torrserver.html` (SVG-контуры, не фото).

- Новые drawable: `ui/design/src/main/res/drawable/ic_set_disk.xml`, `ui/design/src/main/res/drawable/ic_set_trash.xml`; в `PlasmaIcon` добавлены ветки `Disk`, `Trash` (`ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt`).
- `ic_set_download`, `ic_set_upload`, `ic_set_gauge` уже совпадали с макетом — не менялись; `ic_set_server`, `ic_delete` — вне задания, не тронуты.
- `TorrServerParams.kt`: строкам подключены иконки; заголовок карточки «Режим ретрекеров» — `Row` с `PlasmaIconImage(PlasmaIcon.Gauge)`.

Проверка: `./gradlew :app-tv:assembleDebug` — BUILD SUCCESSFUL, exit 0, ~50 с (2026-12-08).

## Шаг 2 — тест фокуса (коммиты `9ea1fbf`, `d00fec1`, `ffc2295`)

Проба `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsFocusProbe.kt` (Instrumentation, запуск `am instrument`, по образцу `EngineSettingsUiProbe`; `compose-ui-test` не используется), зарегистрирована в `app-tv/src/androidTest/AndroidManifest.xml`.

Стенд TorrServer — `ServerSocket` на `127.0.0.1` внутри процесса инструментации: `POST /settings` (`get`/`set`/`def`), `GET /echo` → `MatriX.152`; фикстура `DEFAULT_JSON` совпадает с тестом ViewModel. `torrServerUrl` задаётся через `container.settings.setAll` после запуска activity (container не инициализирован в `onStart`).

Режим `test` — 35 утверждений, все прошли:

- первый фокус — на первой строке группы («Размер кеша»);
- D-pad по группам «Кеш» (6 строк) и «Сеть» (4 строки + карточка «Режим ретрекеров»), описания строк;
- вкладки ретрекеров: вход в карточку, влево до первой вкладки, вправо через весь ряд, вправо останавливается на последней, влево обратно;
- степпер: шаг → «32 МБ», запись на стенд (`CacheSize=33554432`), тост «Настройки сохранены»;
- выбор вкладки пишется сразу (без дебаунса): OK на «Не добавлять» → `RetrackersMode=0` на стенде;
- диалог сброса: фокус на «Отмена», описание результата, Back возвращает фокус на открывшую кнопку; сброс через «Сбросить» → команда `def` на стенде, состояние == `DEFAULT_JSON`, тост, фокус возвращается;
- Back со страницы возвращает фокус на строку «Параметры»; второй Back — на «Торрент-движок» в списке разделов.

**Найден и исправлен дефект (коммит `d00fec1`):** в `SettingsScreen.kt` `LaunchedEffect(returnToEntry)` сбрасывал `returnToEntry = false` до `withFrameNanos` — это меняло ключ эффекта, корутина отменялась до `requestFocus`, и после Back фокус не возвращался на строку «Параметры» (оседал на разделе «Торрент-движок»). Сброс перенесён в конец тела эффекта; проверено на эмуляторе (лог `RETURN-TO-ENTRY success=true` на промежуточной сборке, затем 35/35 на финальной).

Наблюдения (не исправались, вне задания):

- Конкретная вкладка, получающая фокус при входе в карточку «Режим ретрекеров», не нормирована: фактически фокус входит на «Добавлять» (геометрия фокус-поиска Compose). Проба не утверждает конкретную вкладку входа — утверждает вход в карточку (любая из 4) и детерминированный обход ряда от точки входа.
- Иконки строк «Размер кеша», «Предзагрузка», «Упреждающее чтение», «Путь сохранения» не подключены: в задание не входили (подключены только иконки шага 1 и заголовок карточки). Позже подключены исправлением по сверке — `854bdb8`, раздел «Исправления по сверке».

## Шаг 3 — эмулятор tv34 (2026-12-08)

- Эмулятор: `$ANDROID_HOME/emulator/emulator -avd tv34 -port 5632 -no-window -no-snapshot`; загрузка подтверждена (`sys.boot_completed=1`).
- Установлены `app-tv-debug.apk` и `app-tv-debug-androidTest.apk` (`adb install -r` — Success).
- Прогон пробы: `adb -s emulator-5632 shell am instrument -w -e mode test app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.TorrServerParamsFocusProbe` — `count=35`, `INSTRUMENTATION_CODE: -1` (RESULT_OK), exit 0. Финальный контрольный прогон (после удаления диагностических логов) — 2026-12-08, непосредственно перед сбором скриншотов (время хоста 01:53 +05).
- Скриншоты режима `shots` — `adb exec-out screencap -p` по маркерам `STATE:` в logcat, хост-время 01:53:32–01:55:40 (+05), каталог `docs/agents/reports/PILOT-Q3B/`:
  - `section.png` (155 386 Б) — список разделов, фокус на «Параметры»;
  - `cache-top.png` (164 439 Б) — верх страницы «Параметры TorrServer»;
  - `cache-bottom.png` (161 291 Б) — низ группы «Кеш»;
  - `network.png` (162 610 Б) — группа «Сеть»;
  - `retracker-card.png` (163 487 Б) — карточка «Режим ретрекеров»;
  - `reset-dialog.png` (189 189 Б) — диалог подтверждения сброса;
  - `after-cancel.png` (218 848 Б) — после отмены диалога.
  Прогон instrument завершился успешно (`count=2` — утверждения перехода, `INSTRUMENTATION_CODE: -1`). Изображения не открывались (у воркера нет зрения) — зафиксированы только имена и размеры.
- Эмулятор остановлен: `adb -s emulator-5632 emu kill` — OK; `adb devices` — устройств нет (01:56 +05). Запущенных экземпляров не оставлено.

## Шаг 4 — финальные гейты (2026-12-08, время хоста +05)

- Прогон 1, 02:01:00–02:03:49: `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — **exit 1**: `:app-tv:testDebugUnitTest`, 640 тестов, 1 падение — `CloudSignInFlowTest > data on both sides becomes a question that links this TV to the cloud set` (AssertionError; область облачной синхронизации, к изменениям задачи отношения не имеет).
- Изолированно `./gradlew :app-tv:testDebugUnitTest --tests 'app.plasmatv.tv.ui.sync.CloudSignInFlowTest'` — BUILD SUCCESSFUL, exit 0, 28 с.
- Прогон 2, 02:05:30–02:06:00: та же команда — **exit 0**, BUILD SUCCESSFUL 30 с (полный набор тестов, `:app-tv:assembleDebug`, `:app-tv:lintDebug`).

Вывод: единичное падение несвязанного теста, при повторе (изолированно и полным набором) не воспроизвелось. Полные логи: `/tmp/opencode/pq3b-gate.log`, `/tmp/opencode/pq3b-gate2.log`. Риск — в разделе ниже.

## Исправления по сверке (2026-12-08)

По итогам визуальной сверки скриншотов координатором выявлены два дефекта; оба исправлены, каждое — отдельным коммитом.

### Исправление 1 — иконки строк «Кеш» (коммит `854bdb8`)

- Макет `docs/design/design/screens/settings-torrserver.html`: «Размер кеша» → `PlasmaIcon.Cache`, «Упреждающее чтение» → `PlasmaIcon.Forward`; для «Предзагрузки» и «Пути сохранения» контуров в наборе не нашлось — созданы новые drawable `ui/design/src/main/res/drawable/ic_set_route.xml` и `ic_set_folder.xml` (контуры взяты из SVG-макета `settings-torrserver.html`), ветки `PlasmaIcon.Route`/`PlasmaIcon.Folder` в enum (`ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt`).
- `TorrServerParams.kt`: четырём строкам подключён `icon =`, doc-комментарий обновлён.
- Проверка: drawable попали в APK (`unzip -l app-tv-debug.apk`: `res/drawable/ic_set_route.xml`, `ic_set_folder.xml`); сборка и гейты — ниже. Визуальная сверка иконок с макетом (±4 dp) — координатор; изображения не открывались.

### Исправление 2 — «Торрент-движок» не обрезается при статусе «Подключён» (коммит `4a99da5`)

- Причина: у заголовка `SettingsNavItem` стояло `maxLines = 1`; при статусе «Подключён» с точкой под заголовок остаётся ≈124 dp, а «Торрент-движок» в Inter titleMedium 15sp требует ≈127,5 dp → эллипсис «Торрент-дви…». Переименование в «TorrServer» отвергнуто: макет `settings-engine.html` (2026-12-07) подтверждает «Торрент-движок».
- Исправление: `maxLines = 2` в `SettingsNavItem` (`ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt`) — ДС 4 легитимизирует двухстрочные titleM с переносом по дефису; 2 × 20 dp = 40 dp ≤ 44 dp высоты строки.
- Программа-проверка (uiautomator dump обрезку не ловит): новая проба `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/SettingsMenuTitleProbe.kt` (сырой Instrumentation, без новых зависимостей — `ui-test-junit4` в кеше Gradle отсутствует) рендерит все 17 реальных пар «заголовок + статус» из `statusOf` (`SettingsScreen.kt`) настоящими `SettingsNavItem` в настоящей колонке ширины `PlasmaSize.SettingsMenu` (280 dp) и меряет заголовок `TextMeasurer` с реальной типографикой темы (`MaterialTheme.typography.titleMedium`/`bodySmall`) в той ширине, которую строка реально даёт. Утверждения: нет визуального переполнения, ≤2 строки, высота ≤ высоты строки; для перенесённых заголовков первая строка оканчивается на дефис (перенос не посреди слова).
- Прогон на tv34 (порт 5632): `adb -s emulator-5632 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.SettingsMenuTitleProbe` — `count=17`, `INSTRUMENTATION_CODE: -1` (RESULT_OK), exit 0 (2026-12-08, 04:48 +05). Все 17 пар — без обрезки; «Торрент-движок» + «Подключён» — 2 строки (244×76 px блок заголовка), перенос по дефису «Торрент-»/«движок»; аналогично «Торрент-движок» + «Не настроен» — 2 строки.
- Доказательство пробы: скриншот `docs/agents/reports/PILOT-Q3B/fix2-grid.png` (1920×1080 PNG). Изображение не открывалось (у воркера нет зрения) — зафиксированы имя и размер. REV-PQ1 §7 установила: заявление «сетка всех 17 пар» картинкой не подтверждается — `fillMaxSize()` перед `.width(…)` отменял ширину, строки растягивались на 960 dp. Проба исправлена коммитом `1d75815` (раздел «Исправления по REV-PQ1»), снимок переснят исправленной пробой; при реальной высоте строки на экран помещается не все 17 рядов — снимок есть верх сетки, доказательство для всех пар программное (`count=17`).

### Пересъёмка скриншотов (2026-12-08, хост-время 04:50:14–04:52:22 +05)

- Все 7 PNG каталога `docs/agents/reports/PILOT-Q3B/` пересняты после исправлений той же пробой `TorrServerParamsFocusProbe` в режиме `shots`: `adb exec-out screencap -p` по маркерам `STATE:` в logcat; стенд получил `GET /echo` до маркера `section` — статус меню на снимке «Подключён».
- Прогон instrument: `count=2` (утверждения перехода), RESULT_OK, exit 0. Новые размеры: `section.png` 154 986 Б, `cache-top.png` 167 560 Б, `cache-bottom.png` 164 301 Б, `network.png` 162 985 Б, `retracker-card.png` 162 939 Б, `reset-dialog.png` 189 336 Б, `after-cancel.png` 218 765 Б (все 1920×1080 RGBA PNG). Изображения не открывались — только имена и размеры.

### Финальные гейты после исправлений (2026-12-08, хост-время +05)

- `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — **BUILD SUCCESSFUL in 1m 1s, exit 0** (04:56–04:57). Лог: `/tmp/opencode/fix2/gate.log`.
- Эмулятор остановлен: `adb -s emulator-5632 emu kill`; запущенных экземпляров не оставлено.

## Исправления по REV-PQ1 (2026-12-08)

По итогам ревью `docs/agents/reviews/REV-PQ1.md` (коммит `1a325b6`) исправлены пять пунктов: P0, P1-1, P1-2, P1-3 и некорректное доказательство пробы заголовков (REV-PQ1 §7). Каждый пункт — отдельный коммит; перед фиксом снималась красная точка (падающий тест), после — повторная проверка. Остальные пункты ревью (P2-1…P2-6, P3, «Вопросы и вне объёма») — вне объёма этой серии, не тронуты. Зависимости не менялись.

### P0 — снимок привязан к адресу (коммит `5bb949e`)

- Новый `TorrServerTarget` (`app-tv/src/main/kotlin/app/plasmatv/tv/data/TorrServerTarget.kt`): адрес и учётные данные, `toString` с сокрытием пароля. ViewModel принимает `targets: Flow<TorrServerTarget>`; `fetch`/`write`/`restoreDefaults` привязаны к цели — модель одного сервера никогда не записывается на другой.
- Смена цели отменяет идущее чтение и запись, сбрасывает снимок и ошибку, читает настройки заново; `save` строит запись от текущего снимка и отклоняется без цели или снимка. В `AppContainer` — `torrServerTarget(s)` и клиент на цель; страница параметров при открытии вызывает `reload()`.
- Красная точка: `:app-tv:compileDebugUnitTestKotlin` — FAILED, exit 1, `e: ... Unresolved reference 'TorrServerTarget'` (тесты написаны до появления класса). После фикса: 12/12 юнит-тестов VM.

### P1-1 — Back во время загрузки (коммит `c035dce`)

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt`: `BackHandler(inDetails)` → `BackHandler(paramsOpen || inDetails)` на том же месте регистрации — пока страница параметров открыта, Back закрывает её даже на скелете (фокус держит якорь оболочки, `inDetails` при этом false). Поздний ответ не двигает фокус ушедшего: уход со страницы = уничтожение страницы = отмена эффекта.
- Красная точка: проба на tv34 — `focus 'Home', expected 'Параметры'` (Back уводил на главный экран). После фикса: проба 38/38, гейты BUILD SUCCESSFUL in 55s.

### P1-2 — шаг пропал при уходе со страницы (коммит `929f011`)

- Дебаунс степпера жил в `rememberCoroutineScope` строки: Back раньше 600 мс уничтожал строку, и отложенная запись отменялась вместе с ней (число на сервере не менялось, ошибки не было). Теперь `saveDebounced(key, update)` живёт в `viewModelScope`: запись выполняется в окне после последнего нажатия, нажатия одной строки сливаются в одну запись последнего, смена цели отменяет все отложенные записи (P0); уход с раздела отменяет их, как и любую другую работу ViewModel.
- Красная точка: проба на tv34 — Right и Back подряд, без паузы (settle внутри `press()` пропустил бы дебаунс и дал ложно-зелёный шаг); до фикса — `the step was lost: leaving the page cancelled the debounced write; sets=[]`. После фикса: проба 41/41; три юнит-теста VM (ожидание окна, слипание нажатий, отмена сменой цели) — 15/15; гейты BUILD SUCCESSFUL in 52s.

### P1-3 — вторая правка при задержанном ответе (коммит `697c8f6`)

- `save` строил запись от последней *успешной* модели и отменял первую: при задержанном ответе первая правка терялась без ошибки (ревью: `UseDisk=false` терялось при `UseDisk=true` в итоговой записи). Теперь записи копятся от ожидаемой модели — последней отправленной, включая неподтверждённые сервером правки; побеждающая полная модель несёт все правки. Границы: отмена более свежей записью ожидаемую модель не отзывает; падение записи отзывает свою правку — иначе она ехала бы в следующую запись и переключатель щёлкал бы сам; перечитывание, сброс и смена цели отзывают её — свежее чтение есть истина сервера.
- Красные точки: юнит-тест «две правки при задержанном ответе» (первый `set` удержан латчем) — `expected:<false> but was:<true>`; тест отката неудачной правки — `expected:<true> but was:<false>` (неудачная правка ехала в следующую запись). После фикса: 18/18 юнит-тестов VM; проба фокуса на tv34 переснята — `count=41`, `INSTRUMENTATION_CODE: -1` (RESULT_OK), P1-1/P1-2 без регрессий; гейты `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` BUILD SUCCESSFUL in 51s, exit 0 (перед коммитом `697c8f6`).

### P2 — доказательство пробы заголовков (REV-PQ1 §7, коммит `1d75815`)

- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/SettingsMenuTitleProbe.kt`: цепочка `Modifier.fillMaxSize().…width(…)` на ширину не влияла — `fillMaxSize()` закрепляет минимальную ширину за шириной экрана, и `width(PlasmaSize.SettingsMenu)` упирается в неё: строки растягивались на 960 dp, «настоящая колонка 280 dp» была неправдой. Ширина перенесена во внутреннюю колонку; `SettingsNavItem` заполняет её через `fillMaxWidth()`.
- Прогон на tv34: `count=17`, `INSTRUMENTATION_CODE: -1` (RESULT_OK), exit 0 (2026-12-08, 08:09–08:10 +05); «Торрент-движок» + «Подключён» — 2 строки без обрезки. `fix2-grid.png` переснят исправленной пробой (1920×1080 PNG, 84 810 байт; зафиксированы имя и размер, изображение не открывалось). При реальной высоте строки не все 17 рядов помещаются на экран: снимок — верх сетки, доказательство для всех пар — программный счёт (отмечено в KDoc пробы).

### Эмулятор серии (2026-12-08)

- tv34 (порт 5632, `-no-window -no-snapshot`) поднимался на время серии; APK приложения и androidTest устанавливались `adb install -r` (Success). Остановлен: `adb -s emulator-5632 emu kill`; `adb devices` пуст, запущенных экземпляров не оставлено.

### Состав правок (файлы по коммитам)

- `5bb949e` (P0): `app-tv/src/main/kotlin/app/plasmatv/tv/data/TorrServerTarget.kt` (новый), `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`, `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerParams.kt`, `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt`, `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModelTest.kt`.
- `c035dce` (P1-1): `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt`, `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsFocusProbe.kt`.
- `929f011` (P1-2): `TorrServerSettingsViewModel.kt`, `TorrServerParams.kt`, `TorrServerParamsFocusProbe.kt`, `TorrServerSettingsViewModelTest.kt` (пути как выше).
- `697c8f6` (P1-3): `TorrServerSettingsViewModel.kt`, `TorrServerParams.kt`, `TorrServerSettingsViewModelTest.kt` (пути как выше).
- `1d75815` (P2): `SettingsMenuTitleProbe.kt`, `docs/agents/reports/PILOT-Q3B/fix2-grid.png`.

## Что НЕ проверено

- Визуальная сверка скриншотов с макетом `settings-torrserver.html` (допуск ±4 dp) — координатор; изображения не открывались.
- Отступления от макета по focusing-состояниям и цветам — только визуальной сверкой (см. выше).
- Читаемость с дивана — → A02, не проверено.
- HDR/DV/AFR, декодирование на Google TV, 4K HDR — → A02, не проверено.
- Настоящий TorrServer: стенд воспроизводит только протокол `get`/`set`/`def`/`echo`; семантика записи реального сервера не проверялась.
- P1-3 на реальном TorrServer: сценарий задержанного ответа проверен на стенде (удержанный `set`); перезапуск служб реального сервера при `set` и запись во время воспроизведения — не проверялись (REV-PQ1 §8, вне объёма). → A02 для аппаратной части.
- Live-сервисы (TMDB, JacRed) — к задаче не относятся, не запускались.

## Инструменты и зависимости

JDK 21.0.13.1, Gradle 9.9.1 (wrapper), Android SDK (`platforms;android-37.0` по рабочим предпосылкам), AVD `tv34` (эмулятор SDK, порт 5632), adb. Зависимости задачи не менялись.

## Риски и оставшиеся вопросы

- `CloudSignInFlowTest` (e2e облачного входа, добавлен 2026-12-07, коммит `6d1fde8`) падал единично под полной нагрузкой и не повторялся; если падение повторится — разбирать отдельно (гонки MockWebServer/корутин), к PiLOT-Q3B отношения не имеет.
- Фокус-вход во вкладки ретрекеров не нормирован (см. наблюдения шага 2) — если координатор сочтёт нужным, требуется отдельное решение по спецификации TV UX.
- P1-3, гонка отката: если первая запись упала ровно в тот момент, когда более свежая запись с её правкой уже отправлена, неудачная правка всё же дойдёт до сервера вместе с новой (ожидаемая модель более свежей не отзывается; окно — между приходом ответа и отменой задачи, маловероятно). Сериализация записей в этой серии не вводилась — выбран критерий ревью «копятся от ожидаемой модели».

## Изменённые файлы (вся задача)

1. `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerParams.kt` — иконки строк и заголовка карточки (`25e48fc`); иконки четырёх строк «Кеш» (`854bdb8`).
2. `ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt` — `PlasmaIcon.Disk`, `PlasmaIcon.Trash` (`25e48fc`); ветки `Route`/`Folder` и `maxLines = 2` у заголовка `SettingsNavItem` (`854bdb8`, `4a99da5`).
3. `ui/design/src/main/res/drawable/ic_set_disk.xml` — новый (`25e48fc`).
4. `ui/design/src/main/res/drawable/ic_set_trash.xml` — новый (`25e48fc`).
5. `ui/design/src/main/res/drawable/ic_set_route.xml` — новый (`854bdb8`).
6. `ui/design/src/main/res/drawable/ic_set_folder.xml` — новый (`854bdb8`).
7. `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsFocusProbe.kt` — проба (`9ea1fbf`, `ffc2295`); сценарии REV-PQ1 P1-1/P1-2 (`c035dce`, `929f011`).
8. `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/SettingsMenuTitleProbe.kt` — проба обрезки заголовков (`4a99da5`); исправлена по REV-PQ1 §7 — настоящая колонка 280 dp (`1d75815`, раздел «Исправления по REV-PQ1»).
9. `app-tv/src/androidTest/AndroidManifest.xml` — регистрация проб (`9ea1fbf`, `4a99da5`).
10. `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt` — фикс возврата фокуса после Back (`d00fec1`); BackHandler для страницы параметров (`c035dce`).
11. `docs/agents/reports/PILOT-Q3B.md` — этот отчёт.
12. `docs/agents/reports/PILOT-Q3B/*.png` — 7 скриншотов (пересняты после исправлений) + `fix2-grid.png` (доказательство пробы исправления 2; переснят исправленной пробой, `1d75815`).