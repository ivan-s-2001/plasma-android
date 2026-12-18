# LIC-SCREEN-P2 — экран лицензий: ленивый список и фокус

> **Дата:** 2026-12-15
> **Ветка:** `lic-screen-p2-lazy`
> **Основание:** [REV-A10-LIC](../reviews/REV-A10-LIC.md) (строка P2 про `OpenSourceLicenses.kt:61–88`, `Panels.kt:96–97,115–118`)

## Что сделано

1. В [:ui:design/Panels.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Panels.kt) общий каркас панели вынесен в `OptionSheetFrame`, добавлен `LazyOptionSheet` на базе `LazyColumn` (`contentPadding = PaddingValues(PlasmaSpace.x1)`, `verticalArrangement = Arrangement.spacedBy(bodySpacing)`), с параметрами `listState`, `focusReady`, `focusKey` и `initialScrollIndex`.
2. В `OptionSheet` и `LazyOptionSheet` запрос `initialFocus.requestFocus()` обёрнут в `runCatching`, чтобы непривязанный `FocusRequester` не вызывал `IllegalStateException`. В `LazyOptionSheet` при `focusReady == false` (пока загружается манифест) фокус удерживается на кнопке закрытия (`closeLabel`), не теряясь и не перехватываясь скелетонами; при переходе `focusReady` в `true` или смене `focusKey` список сначала при необходимости прокручивается к `initialScrollIndex` (`listState.scrollToItem`), ожидает кадр (`withFrameNanos`) и переводит фокус на целевую строку.
3. В [OpenSourceLicenses.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt) список лицензий переведён с `OptionSheet` + `entries.forEach` на `LazyOptionSheet` с `items(entries, key = { it.id }, contentType = { "license" })`, поднятым над ветвлением `listState = rememberLazyListState()` и чистой функцией выбора цели фокуса/прокрутки `resolveLicenseListFocusTarget(entries, lastOpenedId)`.
4. В [OpenSourceLicensesTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesTest.kt) добавлены юнит-тесты для `resolveLicenseListFocusTarget` и проверки отсутствия eager `entries.forEach`, литеральных `.dp` и `Color(0x…)`.
5. В [OpenSourceLicensesProbe.kt](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesProbe.kt) добавлен instrumentation-пробник для эмулятора: отложенная выдача манифеста (проверка удержания фокуса на «Готово» во время загрузки и переноса фокуса на первую строку после прихода данных), восстановление и прокрутка к строке вне экрана (`License item 70`), холодный вход на `@solidjs/signals (remote-web)`, уход в середину списка и возврат по «Назад» на `lastOpenedId` (`ExoPlayer HDR Utils`), проход D-pad вниз до конца списка (`ZXing Core` → «Готово»).

## Что проверено

| Проверка | Команда | Код, время, результат |
| --- | --- | --- |
| Красный тест до правки | `./gradlew :app-tv:testDebugUnitTest --tests '*OpenSourceLicensesTest*' --offline` | exit 1, 3 s — ошибка компиляции до реализации `resolveLicenseListFocusTarget`. |
| Юнит-тесты экрана лицензий | `./gradlew :app-tv:testDebugUnitTest --tests '*OpenSourceLicensesTest*' --offline` | exit 0, 12 s — прошли после правки. |
| Сборка debug + androidTest APK | `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest --offline` | exit 0, 32 s — `BUILD SUCCESSFUL`. |
| Полный гейт | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin --offline` | exit 0, 9 s — `BUILD SUCCESSFUL`, 231 задача. |
| Эмулятор `tv34` (`emulator-5632`) — контроль | `adb -s emulator-5632 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.OpenSourceLicensesProbe` | exit 0, 51 s, `INSTRUMENTATION_CODE: -1`, `count=8`: отложенный манифест перевёл фокус с «Готово» на `First delayed license`; строка вне экрана `License item 70` прокручена и сфокусирована; холодный вход на `@solidjs/signals (remote-web)`; возврат из текста лицензии на `ExoPlayer HDR Utils`; D-pad вниз до `ZXing Core` → «Готово». |
| Мутация M1 (`LaunchedEffect(Unit)` в `Panels.kt`) | `OpenSourceLicensesProbe` на `emulator-5632` | `INSTRUMENTATION_CODE: 0` (красный): `After delayed manifest arrived expected focus on 'First delayed license', got 'Готово'`. После отката — `count=8`, `INSTRUMENTATION_CODE: -1`. |
| Мутация M2 (`null` вместо `lastOpenedId` в `OpenSourceLicenses.kt`) | `OpenSourceLicensesProbe` на `emulator-5632` | `INSTRUMENTATION_CODE: 0` (красный): `Expected focus restored to 'ExoPlayer HDR Utils \| 0.3.0 · MIT' after Back, got '@solidjs/signals (remote-web) \| 2.0.4 · MIT'`. После отката — `count=8`, `INSTRUMENTATION_CODE: -1`. |
| Мутация M4 (удалён `scrollToItem(initialScrollIndex)` в `Panels.kt`) | `OpenSourceLicensesProbe` на `emulator-5632` | `INSTRUMENTATION_CODE: 0` (красный): `Expected offscreen item 'License item 70' scrolled into view and focused, got 'License item 0'`. После отката — `count=8`, `INSTRUMENTATION_CODE: -1`. |

Кадры эмулятора `tv34`:
- [01-cold-entry-first-row.png](lic-screen-p2/01-cold-entry-first-row.png) — холодный вход, фокус на первой строке.
- [02-return-middle-row.png](lic-screen-p2/02-return-middle-row.png) — возврат из текста лицензии, фокус и прокрутка на `ExoPlayer HDR Utils`.
- [03-end-of-list.png](lic-screen-p2/03-end-of-list.png) — конец списка (`ZXing Core`).

## Что НЕ проверено

- Физический ТВ (читаемость с дивана, плавность прокрутки на целевом устройстве): → A02, не проверено.

## Версии инструментов и зависимостей

- JDK 21, Gradle 9.9.1, Kotlin / Compose / Media3 — по [gradle/libs.versions.toml](../../../gradle/libs.versions.toml).
- `nuvio-engine` AAR `v0.1.8-plasma.1` ([gradle/engine.properties](../../../gradle/engine.properties)).

## Риски и оставшиеся вопросы

- Аппаратная проверка на физическом ТВ отложена до этапа A02.

## Изменённые файлы

- [ui/design/src/main/kotlin/app/plasmatv/design/Panels.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Panels.kt)
- [app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicenses.kt)
- [app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesTest.kt)
- [app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesProbe.kt](../../../app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/OpenSourceLicensesProbe.kt)
- [app-tv/src/androidTest/AndroidManifest.xml](../../../app-tv/src/androidTest/AndroidManifest.xml)
- [docs/agents/reports/LIC-SCREEN-P2.md](LIC-SCREEN-P2.md)
