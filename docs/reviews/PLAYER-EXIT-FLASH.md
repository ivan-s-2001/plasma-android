# PLAYER-EXIT-FLASH — Отчёт по исправлению вспышки экрана раздач при выходе из плеера

> **Дата:** 2026-12-15
> **Ветка:** `exit-flash`
> **Статус:** исправлено; юнит-тесты и `lintDebug` пройдены, живое воспроизведение на `tv34` не проверено (нет конфигурации TMDB/JacRed/TorrServer на эмуляторе)

---

## Причина

При выходе из встроенного плеера (`PlaybackScreen.kt`) в экран-источник (`PlayerOrigin.Screen`, например карточка `Details` или главная `Home`):

1. `PlaybackScreen` в `exit` вызывает `session.close(initial.files.takeIf { returnToFiles })` с `files = null`, что синхронно вызывает `TorrentSelection.exitPlayback(null)` и переводит `selection.state` в `TorrentSelectionState.Idle` (это необходимо до навигации, чтобы `SourcesViewModel.onCleared()` не освободил торрент-сессию до завершения `awaitPositionSave()`).
2. Затем `onExit()` вызывает `nav.returnFromPlayer(origin)`, который удаляет `Sources` из `backStack`.
3. `NavDisplay` (`PlasmaShell.kt`) проигрывает `popTransitionSpec` (`fadeOut(tween(PlasmaMotion.Medium))`) для уходящего экрана `Sources`. На время анимации выхода (и при перекомпозиции в том же цикле) `SourcesScreen` остаётся в композиции с `selection == TorrentSelectionState.Idle`, из-за чего при `autoRun == null` (в т. ч. сценарии `resume` — «Продолжить» с карточки и «Продолжить просмотр» с главной) начинает отрисовываться ветка `TorrentSelectionState.Idle` (экран «Раздачи»), а `showingResults` / `showRail` кратковременно активируются.
4. Аналогично при отмене подготовки через `SourcesBack.LeavePlayer(PlayerOrigin.Screen(...))` в `SourcesBack.perform` сначала сбрасывается `selection.exitPlayback(null)` → `Idle`, затем вызывается `leavePlayer(origin)`.

---

## Что сделано

1. **`app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesBack.kt`**
   - Добавлена функция `internal fun PlayerOrigin.leavesSourcesScreen(): Boolean = this is PlayerOrigin.Screen`, определяющая, что выход с этим `PlayerOrigin` покидает экран `Sources` целиком.
2. **`app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt`**
   - Добавлено состояние `var leavingToScreen by remember { mutableStateOf(false) }`.
   - В `perform(back)` при `back is SourcesBack.LeavePlayer && back.origin.leavesSourcesScreen()` и в `PlaybackScreen(..., onExit = ...)` при `origin.leavesSourcesScreen()` выставляется `leavingToScreen = true` до/вместе с `onPlayerExit(origin)`.
   - `showingResults` и `showRail` подавляются при `leavingToScreen == true` (не запускается поиск раздач и не показывается `NavRail`).
   - При `leavingToScreen == true` `SourcesScreen` завершает композицию до ветки `AutoRun` и `when (selection)` (`if (leavingToScreen) return`), поэтому экран «Раздачи» не рисуется ни одного кадра во время `popTransitionSpec` (`fadeOut`) при возврате к карточке/главной.
   - Существующие сценарии сохранены: `PlayerOrigin.Releases` и `PlayerOrigin.Files` (`leavesSourcesScreen() == false`) по-прежнему возвращают пользователя в список раздач или список файлов соответственно.
3. **`app-tv/src/test/kotlin/app/plasmatv/tv/ui/sources/SourcesBackTest.kt`**
   - Добавлен тест `leaving to a screen origin suppresses the releases list while releases and files keep it`, проверяющий `leavesSourcesScreen()` для `PlayerOrigin.Screen(card)`, `PlayerOrigin.Screen(Home)`, `PlayerOrigin.Releases` и `PlayerOrigin.Files`.

---

## Что проверено

1. **Юнит-тесты и Lint (2026-12-15, после финальной правки):**
   - Команда: `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug`
   - Результат: `BUILD SUCCESSFUL in 1m 31s` (`147 actionable tasks: 16 executed, 131 up-to-date`), код выхода `0`.
   - Предупреждений/ошибок lint нет.
2. **Сборка APK и запуск на эмуляторе `tv34` (2026-12-15):**
   - Команда сборки: `./gradlew :app-tv:assembleDebug` → `BUILD SUCCESSFUL in 36s`, код выхода `0`.
   - Эмулятор `tv34` (`emulator-5554`) запущен без окна, выполнена установка `adb -s emulator-5554 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` → `Success`, запуск `app.plasmatv.tv/.MainActivity` → отображается экран «Каталог недоступен». После проверки эмулятор остановлен (`adb -s emulator-5554 emu kill`). Физический ТВ (`<адрес ТВ>:5555`) не затрагивался.

---

## Что НЕ проверено

- **Сценарии на эмуляторе `tv34` с реальным воспроизведением и записью кадров** (`карточка → смотреть → Назад`, `главная → Продолжить просмотр → Назад`, `список раздач → плеер → Назад`): на чистом эмуляторе `tv34` не настроены TMDB/JacRed/TorrServer («Каталог недоступен»), поэтому живой переход в плеер и обратно с `screenrecord`/скриншотами не выполнен.
- **Физический ТВ (`<адрес ТВ>:5555`):** не проверялось (по условию задачи ТВ не трогать; аппаратная приёмка → `A02`, не проверено).

---

## Версии инструментов и зависимостей

- Gradle: `9.9.1` (из вывода сборки)
- Android Emulator: `37.2.13.0` (`tv34`, Android 14 / API 34 TV)
- Node: `24.15.0`, pnpm: `12.5.1` (`remote-web`)
- Движок: `nuvio-engine` `v0.1.9-plasma.1` (по `gradle/engine.properties`)

---

## Риски и оставшиеся вопросы

- Во время `popTransitionSpec` (`fadeOut` длительностью `PlasmaMotion.Medium`) `SourcesScreen` возвращает пустую композицию поверх `ScreenBackground` в `PlasmaShell`, пока предыдущий экран (`Details`/`Home`) плавно появляется (`fadeIn`). Потребуется визуальная проверка на устройстве с настроенными источниками (или на `A02`), что переход ощущается чисто без мерцания фона.

---

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesBack.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sources/SourcesScreen.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sources/SourcesBackTest.kt`
- `docs/reviews/PLAYER-EXIT-FLASH.md`
