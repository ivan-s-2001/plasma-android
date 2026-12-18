# Q3B-TAILS — REV-PQ1 P2: «Параметры TorrServer» (P2-1…P2-8, включая P2-5.1–5.3)

Дата: 2026-12-08. Ветка `contributor/q3b-tails` (база — `main` `5bca00e`). Задача: исправить открытые P2-пункты повторного ревью REV-PQ1 на экране «Параметры TorrServer» по одному, дешёвые первыми, с красной точкой (падающий тест/проба до правки) и отдельным коммитом на пункт; пункты P3 вне объёма. Коммиты: `fcc1f6d` (P2-5.1), `e0ad910` (P2-5.2), `0ec90f1` (P2-5.3), `9fb61b5` (P2-1), `b10a427` (P2-2), `de6f028` (P2-3), `4531ae3` (P2-4), `857cc87` (P2-7), `f2c1b1b` (P2-8), `abab7ce` (P2-6), коммит отчёта (этот файл). Пуша не было. Перед финальными гейтами выполнен `git merge main` — «Уже актуально» (main не двигался с точки ответвления, слияния нет). `./gradlew --stop` не запускался (правило диспатча).

Порядок правок: P2-5.1 → P2-5.2 → P2-5.3 → P2-1 → P2-2 → P2-3 → P2-4 → P2-7 → P2-8 → P2-6 (тестовое усиление — в конце).

## P2-5.1 — вкладка «Удалять» (коммит `fcc1f6d`, 14:50)

REV-PQ1 P2-5.1: вкладка режимов ретрекеров была «Удалить» вместо «Удалять» (макет); проба автора закрепила опечатку.

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerParams.kt`: `RETRACKER_MODES` — «Удалить» → «Удалять».
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsFocusProbe.kt`: список вкладок пробы приведён к «Удалять».

Пункт только отображения — JVM-тест не добавлялся (правило диспатча); проверка: гейт пункта, обновлённый список вкладок отработал в пробах на tv34 (сценарии P2-3/P2-4/P2-7, см. «Эмулятор»).

## P2-5.2 — «Путь сохранения» (коммит `e0ad910`, 14:51)

REV-PQ1 P2-5.2: у строки «Путь сохранения» не было описания, значение стояло подписью.

- `TorrServerParams.kt`: строка получает `description = "Папка для файла кеша на диске"` (`SettingField` умеет описание и значение справа — как в макете).

Пункт только отображения — JVM-теста нет.

## P2-5.3 — отступ снизу прокрутки (коммит `0ec90f1`, 14:53)

REV-PQ1 P2-5.3: кольцо фокуса «Сбросить к умолчаниям» обрезалось снизу краем прокрутки.

- `TorrServerParams.kt`: отступ снизу добавлен внутрь прокрутки — `Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = PlasmaSpace.SafeTop)` (как у DetailsScreen); кольцо последней строки не обрезается.

Пункт только отображения — JVM-теста нет.

## P2-1 — степпер после сбоя записи (коммит `9fb61b5`, 15:01)

REV-PQ1 P2-1: `set` → 500, строка показывает несохранённое значение («10240 КБ/с» при 20480 на сервере): `remember(initial)` не сбрасывается, потому что сбой не меняет модель.

- `TorrServerSettingsViewModel.kt`: счётчик сбоев записи `failedCount` (отмена операции — не сбой).
- `TorrServerParams.kt`: `StepperRow` принимает `failedCount`, `LaunchedEffect(failedCount)` возвращает строку к `initial` — серверному значению; `failedCount` передан всем шести числовым строкам.

Тесты (красная точка до правки, зафиксирована в логе Gradle-демона): `a failed operation counts up so the rows can return to the server value`, `a cancelled operation is not a failure for the rows` — до правки первый падал, после правки — зелёные.

## P2-2 — шаг вне диапазона UI (коммит `b10a427`, 15:05)

REV-PQ1 P2-2: сервер задаёт значение вне диапазона UI (веб-интерфейс TorrServer не ограничен, например `DownloadRateLimit=20480` > 10240); `coerceIn` тянул его к границе против стрелки — одно «Вправо» давало 10240, и это уходило на сервер.

- `TorrServerParams.kt`: `internal fun stepValue(value, delta, range): Long?` — «Вправо» выше максимума и «Влево» ниже минимума ничего не делают; стрелка навстречу диапазону, наоборот, притягивает значение к границе (20480 → 10240).

Тесты: новый файл `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsStepTest.kt`, 6 тестов (красная точка до правки, лог демона: `right above the maximum does not decrease the value FAILED`, `left below the minimum does not increase the value FAILED` и др.). Это же закрывает подпункт P2-6 «тестов диапазонов степперов нет».

## P2-3 — вход в карточку ретрекеров (коммит `de6f028`, 15:19)

REV-PQ1 P2-3: выбрано «Заменять», D-pad вниз ставил фокус на «Добавлять» — случайный OK менял режим. Экран собрал свою копию вкладок без контракта `SegmentedSetting` («вход по стрелке попадает на выбранную»).

- `TorrServerParams.kt`: `SegmentedTabs` получает `Modifier.focusProperties { onEnter = { chosen.requestFocus() }; onExit = отмена на «Вправо» с последней вкладки }.focusGroup()` и `selectedFocus = chosen` — тот же контракт, что у `SegmentedSetting`.

Проверка: сценарий пробы — стенд отвечает `RetrackersMode=3` («Заменять»); до правки фокус попадал на соседнюю «Добавлять» (красная точка), после правки — зелёный.

## P2-4 — «Изменить адрес» (коммит `4531ae3`, 15:24)

REV-PQ1 P2-4: OK на кнопке «Изменить адрес» закрывал страницу ошибки, фокус оказывался на «Торрент-движок» в меню, а не на «Адрес сервера».

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt`: состояние `returnToAddress` и `addressFocus`; `onClose = { paramsOpen = false; returnToAddress = true }`, `LaunchedEffect` возвращает фокус к строке «Адрес сервера» (тот же паттерн, что у Back из параметров → «Параметры»).

Проверка: сценарий пробы — стенд отвечает 500 на `get` (состояние ошибки страницы), «Изменить адрес» → фокус на «Адрес сервера» (до правки фокус уходил в меню — красная точка).

## P2-7 — поздний ответ и меню (коммит `857cc87`, 15:44)

REV-PQ1 P2-7 (остаток P1-1): во время загрузки (стенд держал `get` 25 с) «Влево» уводило фокус в навигационную рейку — поздний ответ выдёргивал фокус из «Настройки» обратно на «Размер кеша».

- `ui/design/src/main/kotlin/app/plasmatv/design/Focus.kt`: `FocusShell.menuFocused` (`railFocused || railAllowed`) — меню держит фокус или собирается его принять.
- `TorrServerParams.kt`: фокус первой строки берётся только если `shell?.menuFocused != true` — вне шелла и пока пользователь в меню, фокус не отнимается.

Проверка: сценарий пробы — хост отрендерен как шелл с меню и якорем; стенд держит `get`, «Влево» в меню, разблокировка `get` — фокус остаётся на «Настройки» (до правки уводился — красная точка). Проба зелёная: `count=51`, `INSTRUMENTATION_CODE: -1` (tv34).

## P2-8 — правка во время сброса (коммит `f2c1b1b`, 16:03)

REV-PQ1 P2-8: переключатель во время сброса отменял его: `def recv`, `get recv`, затем `set` с досбросовым `CacheSize` — сброс молча терялся.

- `TorrServerSettingsViewModel.kt`: на каждый сброс — `resetOutcome: CompletableDeferred<Boolean>?` (значение — только успех); `save()` во время сброса запускает цепную задачу, ожидающую результат: успешный сброс даёт базу записи (`expected ?: content` — снимок результата сброса), сбойный или отменённый (смена цели) правку молча отклоняет. Новый сброс заменяет идущий — цепная правка старого сброса видит свой исход и отклоняется. Сброс во время записи по-прежнему отменяет запись — осознанное действие диалога («побеждает последний»), зафиксировано в KDoc.

Тесты (красная точка до правки, лог демона — оба FAILED ×2): `an edit during the reset waits for its result and rides on it` (усилен до `copy(useDisk = true)` с проверкой `UseDisk=true` — правка не теряется и в булевой строке), `an edit waiting on a failed reset is not accepted`. Класс ViewModel: 22/22 зелёных.

## P2-6 — мутации и проба заголовков (коммит `abab7ce`, 16:31)

Четыре подпункта REV-PQ1 P2-6:

1. **Мутация 9** (`changedFieldNames` сравнивает с умолчанием модели вместо снимка `raw` — правка «32 МБ → 64 МБ (умолчание)» молча не записывается): тест `a field changed to its default value is still written because the server state differs` (`engine/torrserver/src/test/kotlin/app/plasmatv/engine/torrserver/TorrServerSettingsClientTest.kt`) — правка ровно на значение по умолчанию уходит на сервер полностью (`sets["CacheSize"] == 67108864`, размер тела равен снимку). Красная точка: под временной мутацией (`val base: JsonObject? = null` в `changedFieldNames`) падал только этот тест; мутация возвращена, `:engine:torrserver:test` зелёный.
2. **Мутация 10** (убрана отмена предыдущей записи — «побеждает последняя» не проверялась): тест `the last write wins and the cancelled write never lands` (`TorrServerSettingsViewModelTest.kt`). Красная точка: под временной мутацией (закомментирован `operationJob?.cancel()`) — `java.lang.AssertionError at TorrServerSettingsViewModelTest.kt:605`, сообщение «the cancelled write counted as well; the last one must win expected null, but was:<2>»; мутация возвращена, 23/23 зелёных, `git diff --stat` по исходникам чист.
3. **Проба меряет реальный компонент**: старая `SettingsMenuTitleProbe` проходила 17/17 даже при `maxLines = 1` в `SettingsNavItem` — она меряла свой `TextMeasurer` с захардкоженным maxLines, а не компонент. Исправление: шов `onTitleLayout: (TextLayoutResult) -> Unit = {}` в `SettingsNavItem` (`ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt`; tv-material 1.1.0 `Text.onTextLayout` проверен по исходникам), проба перехватывает реальные `TextLayoutResult` через `AtomicReferenceArray` по индексам кейсов и полностью выбросила самоизмерение (`TextMeasurer`, ручная геометрия `titleWidth`/`statusWidth`). Мутация `maxLines = 2 → 1`: проба красная («Торрент-движок» + «Не настроен» обрезается: 1 стр., 231×36, `INSTRUMENTATION_CODE: 0`); возврат — зелёная, `count=17`, `INSTRUMENTATION_CODE: -1`.
4. **Диапазоны степперов**: уже покрыты P2-2 (`TorrServerParamsStepTest`, 6 тестов) — новой работы не потребовалось.

При переработке пробы базовый прогон на чистом компоненте неожиданно упал: «Синхронизация» + «Включена» — `1 стр., 262×0`, `hasVisualOverflow=true`. Диагностика (программная, без зрения): 17 вариантов статусов не помещаются на экран так, как реальное меню из 9 пунктов; строки ниже сгиба получают от Column урезанную высоту (`maxHeight = 0`), а ширина — на которой держится проверка заголовка — не меняется (`minWidth = maxWidth`). Исправление: холст пробы обёрнут в `verticalScroll` — обёртка измерения даёт каждой строке естественную высоту; реальное меню (9 пунктов ≈ 476 dp) помещается на экран 960×540 dp без прокрутки. После — 17/17 зелёных.

## Эмулятор tv34 (2026-12-08)

- AVD `tv34`, порт 5632, `-no-window -no-snapshot`; APK приложения и androidTest установлены `adb -s emulator-5632 install -r`.
- Пробы запускались `adb -s emulator-5632 shell am instrument -w -e mode test …`; вердикт — по выводу (`count=`/`INSTRUMENTATION_CODE: -1` — green; `failure=`/`INSTRUMENTATION_CODE: 0` — red), shell-код возврата 0 даже при падении.
- `TorrServerParamsFocusProbe`: сценарии P2-3/P2-4/P2-7; зелёный прогон после P2-7 — `count=51`. `SettingsMenuTitleProbe` (P2-6): green `count=17`; red под мутацией `maxLines = 1`.
- Скриншоты пробы пишутся во внутреннее хранилище приложения (`files/settings-menu-title/`); изображения не открывались (у воркера нет зрения), визуальная сверка — за координатором.
- Эмулятор остановлен по окончании: `adb -s emulator-5632 emu kill` → `OK: killing emulator, bye bye`; в `adb devices` остались только два чужих сетевых устройства (192.0.2.5:5555, 192.0.2.94:5555 — не тронуты); запущенных экземпляров не оставлено.

## Гейты (2026-12-08)

По каждому пункту: `./gradlew :app-tv:testDebugUnitTest --tests '*TorrServer*' :app-tv:assembleDebug` — 10 прогонов, все BUILD SUCCESSFUL, exit 0. Первый (P2-5.1) — 1m 12s (холодный); последующие с тёплым демоном заметно быстрее (зафиксированы: P2-8 — 6s, P2-6 — 7s; точные времена средних прогонов по пунктам отдельно не фиксировались).

Дополнительно для P2-6: `./gradlew :engine:torrserver:test :ui:design:testDebugUnitTest` — BUILD SUCCESSFUL, exit 0, 5s. У `:ui:design` нет тестовых исходников (`ui/design/src` содержит только `main`) — его проверка это проба на эмуляторе.

Финальные: `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug`:

1. Первый прогон — BUILD FAILED in 2m 5s: `CloudSignInFlowTest > data on both sides becomes a question that links this TV to the cloud set` — существующий нестабильный тест облачного входа, к правкам отношения не имеет (падал единично и в диспатче PILOT-Q3B).
2. Повтор — BUILD SUCCESSFUL in 678ms (большей частью up-to-date).
3. `./gradlew test --rerun` — BUILD SUCCESSFUL in 19s, но `:app-tv:testDebugUnitTest` остался UP-TO-DATE (lifecycle-задача `test` не понудительно переисполняет Android-вариант) — для `:app-tv` не доказательство.
4. `./gradlew :app-tv:testDebugUnitTest --rerun` — BUILD SUCCESSFUL in 38s: 660 тестов, 0 падений (результаты XML).
5. Финальная запись: `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — exit 0, BUILD SUCCESSFUL in 8s (лог: `/tmp/opencode/final-gate.log`).

После коммита отчёта финальные гейты повторены (docs-only коммит): BUILD SUCCESSFUL, exit 0.

## Что НЕ проверено

- Пункты P3 (ложные комментарии в `TorrServerParams.kt`/`TorrServerSettingsViewModel.kt`, статус A08 в roadmap, иконки тостов, центровка подписи строки «Параметры») — вне объёма диспатча, не тронуты.
- Визуальная сверка с макетом `settings-torrserver.html` (допуск ±4 dp) — координатор; изображения не открывались (нет зрения).
- Читаемость с дивана, аппаратные пункты — → A02, не проверено (физического ТВ нет; эмулятор не подтверждает аппаратное поведение).
- Настоящий TorrServer: стенд воспроизводит только протокол `get`/`set`/`def`/`echo`; семантика реального сброса/записи (включая сбой `def` на живом сервере) не проверялась.
- Live-сервисы (TMDB, JacRed) — к задаче не относятся, не запускались.

## Инструменты и зависимости

JDK 21.0.13.1, Gradle 9.9.1 (wrapper), Android SDK (`platforms;android-37.0`), AVD `tv34` (порт 5632), adb. Зависимости задачи не менялись; исходники tv-material 1.1.0 извлечены для проверки `Text.onTextLayout` (`/tmp/opencode/tvm`).

## Риски и оставшиеся вопросы

- Нестабильный `CloudSignInFlowTest`: повторился на первом прогоне финальных гейтов (под параллельной нагрузкой 47 задач), не воспроизведён ни повтором, ни принудительным полным прогоном 660 тестов; риск известен с диспатча PILOT-Q3B — если повторится, разбирать отдельно (гонки MockWebServer/корутин), к этим правкам отношения не имеет.
- P2-8: сброс во время записи по-прежнему отменяет запись — осознанное решение (действие диалога, «побеждает последний»); обратное направление (правка во время сброса) теперь ждёт результата сброса.
- Шов `onTitleLayout` в `SettingsNavItem` — тестовый (значение по умолчанию `{}`), поведение компонента не меняет.
- Обёртка `verticalScroll` в пробе — только мера измерения холста (естественная высота строк); ширина строк, на которой держатся проверки заголовка, не меняется.

## Изменённые файлы (вся задача)

По коммитам (суммарно 10 файлов, +531/−80, без отчёта):

1. `fcc1f6d` (P2-5.1): `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerParams.kt`, `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsFocusProbe.kt`.
2. `e0ad910` (P2-5.2): `TorrServerParams.kt`.
3. `0ec90f1` (P2-5.3): `TorrServerParams.kt`.
4. `9fb61b5` (P2-1): `TorrServerParams.kt`, `TorrServerSettingsViewModel.kt`, `TorrServerSettingsViewModelTest.kt`.
5. `b10a427` (P2-2): `TorrServerParams.kt`, `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsStepTest.kt` (новый).
6. `de6f028` (P2-3): `TorrServerParams.kt`, `TorrServerParamsFocusProbe.kt`.
7. `4531ae3` (P2-4): `SettingsScreen.kt`, `TorrServerParamsFocusProbe.kt`.
8. `857cc87` (P2-7): `TorrServerParams.kt`, `ui/design/src/main/kotlin/app/plasmatv/design/Focus.kt`, `TorrServerParamsFocusProbe.kt`.
9. `f2c1b1b` (P2-8): `TorrServerSettingsViewModel.kt`, `TorrServerSettingsViewModelTest.kt`.
10. `abab7ce` (P2-6): `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/SettingsMenuTitleProbe.kt`, `TorrServerSettingsViewModelTest.kt`, `engine/torrserver/src/test/kotlin/app/plasmatv/engine/torrserver/TorrServerSettingsClientTest.kt`, `ui/design/src/main/kotlin/app/plasmatv/design/Settings.kt`.
11. Коммит отчёта: `docs/agents/reports/Q3B-TAILS.md` (этот файл).

---

# Исправления по REV-Q3B-TAILS

Дата: 2026-12-08. Ревью [REV-Q3B-TAILS](../reviews/REV-Q3B-TAILS.md) слито в `73ec66d` (17:05): вердикт «merge после правок» — P0 (зависание главного потока) и P1 (строка пути разваливается), плюс выжившие мутации M1/M4. Пункты исправлены по одному, с красной точкой до правки и отдельным коммитом на пункт. Коммиты: `ce1ddc5` (P0, 17:30), `e0edd7e` (P1, 20:51), `533c9ea` (P2-M1, 21:00), `523d60a` (P2-M4, 21:02), коммит отчёта (этот раздел). Пуша не было. `./gradlew --stop` не запускался. Вопросы рецензии §9 (шаг степпера во время сброса поверх умолчаний) — вне объёма, не тронуты.

## Честность: раздел 8 рецензии

Предыдущий отчёт (этот файл, пункты P2-8 и P2-5.2) **оказался неверен на устройстве**, рецензия подтвердила:

- **P2-8 (`f2c1b1b`)**: «правка ждёт сброс и строится от результата» — верно только на тестовом диспетчере; на настоящем `Dispatchers.Main.immediate` правка во время успешного сброса зацикливала главный поток (находка P0, свидетельство рецензии: `MAIN THREAD STUCK defs=1 sets=0`). Исправлено `ce1ddc5`.
- **P2-5.2 (`e0ad910`)**: «значение справа — как в макете» — верно лишь для короткого пути; при пути рецензии `/storage/emulated/0/Android/data/ru.yourok.torrserve/files/torrents-cache` значение вытесняло название и описание строки (находка P1). Исправлено `e0edd7e`.

Заявления рецензии §8 про пробы `count=51`/`17`, red при `maxLines = 1` и 660 тестов — подтверждены, в них отчёт не завышал.

## P0 — правка во время успешного сброса (коммит `ce1ddc5`, 17:30)

`TorrServerSettingsViewModel.kt`, `resetToDefaults`: в finally-блоке флаг сброса снимается **до** сигнала (`resetOutcome = null` раньше `outcome.complete(done)`). На настоящем `immediate` Main `outcome.complete` возобновляет ожидающую правку синхронно, внутри себя; пока флаг ещё взведён, правка ревенилась в ту же цепь — главный поток крутился, запись не уходила. После перестановки правка видит снятый флаг и ложится на результат сброса.

- Тест: `an edit during a successful reset lands with the immediate main` (`TorrServerSettingsViewModelTest.kt:791`) + новый `ImmediateSingleThreadMain` — Main с настоящей семантикой `immediate` (`isDispatchNeeded = false` на своём потоке), воспроизводит поведение Android Main; авторский `SingleThreadMain` всегда диспетчеризовал и слепоту к P0 маскировал.
- Красная точка: до перестановки тест падал — «timed out waiting for the edit after the reset; savedCount: 1» (правка не доходит, цепь крутится). После: 24/24.
- Критерий рецензии («правка доходит до сервера и не блокирует поток при настоящей семантике `immediate`») выполнен: тест проверяет и `savedCount = 2`, и что запись построена от результата сброса (`CacheSize = 16777216`), и отсутствие ошибки.

## P1 — длинный путь вытесняет подпись «Путь сохранения» (коммит `e0edd7e`, 20:51)

- Токен: `PlasmaSize.SettingValueMax = 160.dp` ([Tokens.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt):51); зеркало `remote-web/src/tokens.css` (байт-в-байт, генератор `scripts/tokens.mjs` и тест токенов — правка включена в тот же коммит); заметка в дизайн-системе §7.6 ([18-design-system.md](../../design/18-design-system.md)).
- `SettingField` (`SettingsScreen.kt`): значение в `trailing` получило `maxLines = 1`, `TextOverflow.Ellipsis` и `Modifier.widthIn(max = PlasmaSize.SettingValueMax)` — значение сокращается в своей доле ширины, название и описание видны при любом пути. Новый шов `onValueLayout: (TextLayoutResult) -> Unit = {}` подключён через `onTextLayout` — добавлен **до** геометрической правки, чтобы красная точка меряла настоящее поведение, а не заглушку.
- Проба: `SettingFieldValueProbe.kt` (зарегистрирована в androidTest-манифесте) — воспроизводит настоящую цепочку контейнеров (отступы ContentStart/SafeEnd → Row spacedBy ×8 → placeholder меню 280dp + колонка деталей с весом = 488dp) и рендерит **настоящий** `SettingField` с путём рецензии, более длинным путём и коротким контролем; высота строки меряется `onGloballyPositioned`, без зрения.
- Красная точка: «the value took 2 lines — the row grows and the description drops out» (`INSTRUMENTATION_CODE: 0`).
- Зелёная: `count=4`, `INSTRUMENTATION_CODE: -1` на `tv34` (плотность 2.0): значение 320px ≤ 320px (= 160dp × 2.0), одна строка; высота строки 112px (= 56dp, обычная); короткий путь — 236px собственной ширины (не растягивается).
- Критерий рецензии («при любом пути видны название и описание, высота строки обычная; значение сокращается или переносится в своей доле ширины») выполнен. Отклонённые альтернативы: `weight` в RowScope (инвазивно для API `SettingField`), пропорциональный `fillMaxWidth(fraction)` (доля зависит от контейнера).

## P2-M1 — откат строки после сбоя записи (коммит `533c9ea`, 21:00)

Критерий рецензии P2-1: сценарий «`set` → 500, строка показывает серверное значение»; мутация M1 (удалён `LaunchedEffect(failedCount)`, `TorrServerParams.kt:261`) выживала — JVM-тесты и проба были зелёными.

- Стенд пробы фокуса получил возможность `failSet` (как существующая `failGet`): `set` отвечает 500, состояние не смешивается, в `sets` не пишется.
- Блок пробы после P1-2: `failSet = true` → страница «Размер кеша» → «Вправо» (16 → 32 МБ, дебаунс 600 мс) → `set` → 500 → строка откатывается к «16 МБ». Проверки: «16 МБ» на экране, «32 МБ» отсутствует, `set` реально доходил до стенда, `sets` пуст, состояние стенда сохранило `CacheSize:16777216`.
- Красная точка под M1 (мутация временно удалена): «the failed write rolls the row back to the server value: '16 МБ' is not on screen: … 32 МБ … Не удалось сохранить», `INSTRUMENTATION_CODE: 0` — строка осталась с несохранённым значением.
- Зелёная после возврата мутации: `count=55` (было 51), `INSTRUMENTATION_CODE: -1`; `git diff` — только проба, боевой код не менялся.

## P2-M4 — тест сбойного сброса ловит принятую правку (коммит `523d60a`, 21:02)

Критерий рецензии P2-2: тест «правка при сбойном сбросе не принимается» должен падать на мутации M4 (`if (ok) save(update)` → `save(update)`); барьеры на Main и io раньше проходили, чем асинхронный запрос OkHttp долетал до стаба, и пустой список не отличал отказ от опоздавшего запроса.

- Тест `an edit waiting on a failed reset is not accepted` (`TorrServerSettingsViewModelTest.kt:745`) переделан на сигнал: латч `setArrived` вешается на хук `onRequestRecorded` — ожидание **прихода `set`-запроса к стабу** (`LEAK_WINDOW_MS = 3_000`, длиннее окна дебаунса 600 мс), а не барьеры и не пустой список.
- Красная точка под M4: ровно 1 падение из 24 — «the edit waiting on the failed reset was accepted: a set reached the server» (цепная запись при сбойном сбросе реально уходила).
- Зелёная после возврата мутации: 24/24; `git diff` ViewModel чист.

## Прогоны

| Команда | Exit | Итог |
| --- | ---: | --- |
| `./gradlew :app-tv:testDebugUnitTest --tests '*TorrServer*' :app-tv:assembleDebug` (после каждого пункта) | 0 | BUILD SUCCESSFUL; TorrServerSettingsViewModelTest 24/24, TorrServerParamsStepTest 6/6, TorrServerDiscoveryTest 1/1 |
| `am instrument … SettingFieldValueProbe` (`tv34`) | 0 | `count=4`, `INSTRUMENTATION_CODE: -1` (красная точка до правки: `INSTRUMENTATION_CODE: 0`) |
| `am instrument … TorrServerParamsFocusProbe` (`tv34`) | 0 | `count=55`, `INSTRUMENTATION_CODE: -1` (красная точка под M1: `INSTRUMENTATION_CODE: 0`) |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` (финал, 21:04) | 0 | BUILD SUCCESSFUL in 1m 4s; 1107 тестов всех модулей, 0 падений, 0 ошибок, 5 пропусков (live-тесты без переменных окружения); app-tv — 661 (660 + новый P0-тест) |
| lint | 0 | 0 ошибок, 44 предупреждения — в файлах задачи ни одного (сверка `lint-results-debug.txt`) |
| `adb -s emulator-5632 emu kill` | 0 | эмулятор остановлен, `adb devices` пуст |

Нестабильный `CloudSignInFlowTest` в финальном прогоне не повторился.

## Не проверено

- Настоящий TorrServer: стенд воспроизводит только протокол `get`/`set`/`def`; семантика реального сброса/записи (включая сбой `def` на живом сервере) не проверялась.
- Физический ТВ и читаемость с дивана → A02, не проверено; эмулятор `tv34` аппаратную приёмку не подтверждает.
- Пиксельная сверка с макетом не выполнялась (проба меряет геометрию программно, без зрения).
- Вопросы рецензии §9 (шаг степпера во время сброса пишет абсолютное значение поверх умолчаний) — вне объёма, поведение не менялось.

## Инструменты и зависимости

JDK 21.0.13.1, Gradle 9.9.1 (wrapper), Android SDK (`platforms;android-37.0`), AVD `tv34` (порт 5632, `-no-window -no-snapshot`), adb. Зависимости задачи не менялись.

## Риски и оставшиеся вопросы

- Шов `onValueLayout` в `SettingField` — тестовый (значение по умолчанию `{}`), поведение компонента не меняет; живой вызов его не передаёт.
- `failSet` на стенде — только возможность пробы; боевой код не затронут (коммит `533c9ea` — один файл пробы).
- P0 исправлен перестановкой в finally: любой будущий код, читающий `resetOutcome` после `outcome.complete`, вернёт гонку — защита только тестом с immediate Main.

## Изменённые файлы (исправления по REV-Q3B-TAILS)

1. `ce1ddc5` (P0): `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt`, `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModelTest.kt`.
2. `e0edd7e` (P1): `ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt`, `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt`, `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/SettingFieldValueProbe.kt` (новый), `app-tv/src/androidTest/AndroidManifest.xml`, `docs/design/18-design-system.md`, `remote-web/src/tokens.css`.
3. `533c9ea` (P2-M1): `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/TorrServerParamsFocusProbe.kt`.
4. `523d60a` (P2-M4): `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModelTest.kt`.
5. Коммит отчёта: этот файл.