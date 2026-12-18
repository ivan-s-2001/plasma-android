# SEARCH-NOTICE-LAYOUT — плашка «Ищем через …» и кнопка «Отмена»

> **Дата:** 2026-12-15
> **Ветка:** `notice-layout`
> **Связанные макеты:** [releases-switching.html](../design/design/screens/releases-switching.html), [releases-fallback.html](../design/design/screens/releases-fallback.html), [дизайн-система](../design/18-design-system.md)

## Что сделано

1. **Убрано наложение плашки на скелетон** (`app-tv/.../ui/sources/SourcesScreen.kt`, `ReleaseResults`):
   - В ветке `LoadState.Loading` `Box` заменён на `Column` с `Arrangement.spacedBy(PlasmaSpace.x3)` (12 dp): `searchProgress()` (`SearchNotice`) располагается над `SkeletonList` без наложения на первую строку скелетона.
   - При отсутствии плашки (`NoticePlacement.None`) `searchProgress()` ничего не эмитит и лишний отступ не добавляется.
   - Фокус и восстановление фокуса (`noticeFocus`, `focusFirst`) сохранены без изменений.
2. **Кнопка «Отмена» в `SearchNotice` переведена на `OutlinedButton` с компактным размером** (`ui/design/.../Tokens.kt`, `ui/design/.../Components.kt`, `app-tv/.../ui/sources/SearchSourceSheet.kt`):
   - В `PlasmaSize` добавлен токен `NoticeButton = 32.dp` (по макету `releases-switching.html`: `64 px` = `32 dp`).
   - В `OutlinedButton` (`:ui:design`) добавлен параметр `height: Dp = Dp.Unspecified` (по умолчанию сохраняется `heightIn(min = PlasmaSize.Button)` = `44 dp`).
   - В `SearchNotice` (единственный вызов в приложении — `SourcesScreen.kt`, проверено по `grep SearchNotice`) плеерная `GhostButton` заменена на `OutlinedButton(..., height = PlasmaSize.NoticeButton)` с явным стилем текста `MaterialTheme.typography.labelLarge` (`Inter SemiBold 14 sp`).
   - Внутренние отступы и цвета `SearchNotice` приведены к макету `releases-switching.html`: `heightIn(min = PlasmaSize.NoticeRow)` (`44 dp`), `padding(start = PlasmaSpace.x3, end = PlasmaSpace.SmallGap)` (`12 dp` / `6 dp`), `spacedBy(PlasmaSpace.x3)` (`12 dp`), счётчик «N из M» цветом `PlasmaColors.TextTertiary`, `TextOverflow.Ellipsis` для заголовка и подзаголовка.
   - В фокусе (`1.04f` + `FocusOutset = 4.dp`, итого `~41.6 dp`) кнопка и её белая рамка целиком помещаются внутри `44 dp` плашки без обрезки и наезда на счётчик.
3. **Пробник для воспроизведения на эмуляторе** (`app-tv/src/androidTest/.../UiProbe.kt`):
   - Добавлен режим `-e screen release-switching` (параметр `-e focused true|false`) для рендера шапки «Раздачи», `SearchNotice` и `SkeletonList` в обоих состояниях фокуса.

## Что проверено и чем

- **Юнит-тесты и lint (`2026-12-15`):**
  - Команда: `./gradlew :app-tv:testDebugUnitTest --tests '*Sources*' --tests '*SearchNotice*' :app-tv:lintDebug`
  - Результат: `BUILD SUCCESSFUL in 2m`, код выхода `0` (`SearchNoticePlacementTest`, `ReleaseScreenLanguageTest`, `SourcesBackTest`, `lintDebug`).
- **Сборка APK и androidTest (`2026-12-15`):**
  - Команда: `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest`
  - Результат: `BUILD SUCCESSFUL in 37s`, код выхода `0`.
- **Эмулятор `tv34` (`emulator-5554`, `2026-12-15`):**
  - Команды: `adb -s emulator-5554 shell am instrument -w -e screen release-switching -e focused true -e seconds 6 app.plasmatv.tv.debug.test/app.plasmatv.tv.playback.UiProbe` и аналогично с `-e focused false`.
  - Скриншоты:
    - [focused.png](SEARCH-NOTICE-LAYOUT/focused.png) — фокус на кнопке «Отмена»: плашка над скелетоном, кнопка и рамка фокуса полностью внутри плашки, «2 из 7» отделён от рамки, шрифт `Inter SemiBold` совпадает с остальным текстом.
    - [unfocused.png](SEARCH-NOTICE-LAYOUT/unfocused.png) — фокус на чипе «Источник: Авто»: кнопка «Отмена» отображается как компактная вторичная кнопка `Surface3` внутри плашки.
  - Против макета `releases-switching.html`: плашка на `y = 120 dp` (макет `124 dp`, Δ 4 dp), скелетон на `y = 176 dp` (макет `180 dp`, Δ 4 dp), высота плашки `44 dp` (макет `44 dp`), высота кнопки `32 dp` (макет `32 dp`) — в пределах допуска ±4 dp.

## Что НЕ проверено

- Физический ТВ (`<адрес ТВ>:5555` не затрагивался по условию задачи; читаемость с дивана и 4K HDR → A02, не проверено).
- Живой перебор серверов с реальной сетью на экране «Раздачи» (на эмуляторе проверялось через `UiProbe -e screen release-switching`).

## Версии инструментов/зависимостей

- JDK 21, Gradle 9.9.1, Kotlin 2.4.21, эмулятор `tv34` (`API 34`).

## Риски и оставшиеся вопросы

- Рисков не выявлено: `OutlinedButton` без параметра `height` сохраняет прежнее поведение во всех остальных экранах.

## Изменённые файлы

- `ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt`
- `ui/design/src/main/kotlin/app/plasmatv/design/Components.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SearchSourceSheet.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt`
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/playback/UiProbe.kt`
- `docs/reviews/SEARCH-NOTICE-LAYOUT.md`
- `docs/reviews/SEARCH-NOTICE-LAYOUT/focused.png`
- `docs/reviews/SEARCH-NOTICE-LAYOUT/unfocused.png`
