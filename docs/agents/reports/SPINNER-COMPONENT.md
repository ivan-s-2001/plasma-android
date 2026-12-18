# SPINNER-COMPONENT — один спиннер ожидания вместо ручных Canvas-колець

Дата: 2026-12-15. Ветка `q-spinner-component` (база — `main` `85f64c71`). Задача: реестр
[shared-components.md](../shared-components.md), «Найденные дубли» п.2 — спиннеры нарисованы на `Canvas`
в нескольких местах, общего компонента нет. Эталон вида — кольцо поиска шага 4 онбординга
(`docs/design/18-design-system.md` 6, строка «Спиннер ожидания»: одна дуга на экран, только пока ожидание
реально идёт; при известном сроке — таймер текстом 1 Гц). Пуша не было, в main не сливалось,
`./gradlew --stop` не выполнялся; настоящие ТВ (<адрес ТВ>, <адрес ТВ>), облачные аккаунты и настоящий
TorrServer не трогались.

## Что сделано

1. **Компонент** [WaitingSpinner](../../ui/design/src/main/kotlin/app/plasmatv/design/Spinner.kt) в `:ui:design`:
   одна дуга 90° поверх кольца `surface4`, дуга `plasma`; размер и обводка — токены
   `PlasmaOnboarding.Spinner` (11 dp) и `PlasmaOnboarding.SpinnerStroke` (1.5 dp), без литералов `.dp`/`Color(0x…)`.
   «Меньше анимаций» оставляет дугу статичной (27-ui-performance). Параметр `spinning = false` рисует дугу без
   бесконечной анимации — для мест, где постоянная анимация не оправдана ценой (вход по коду, сопряжение пульта).
2. **Замена ручных спиннеров** (три места в `app-tv`; два кольца в `SyncSwitchPrompt.kt` уже убраны
   веткой `SWITCH-PROMPT-PROGRESS-REUSE`, пункт реестра был устаревшим):
   - `WaitingRing` в [CloudAuthorizationPanel.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt) → `WaitingSpinner(spinning = false)`;
   - кольцо `PairingTimer` в [RemoteSection.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/RemoteSection.kt) → `WaitingSpinner(spinning = false)`;
   - `Spinner` в [OnboardingTorrent.kt](../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt) → `WaitingSpinner()` (вращение, как прежде).
   `drawArc` в `app-tv/src/main` не осталось (grep). Кольца Design/Player/Watch (`:ui:design`) — не спиннеры
   неопределённой загрузки (шаги и прогресс), не тронуты.
3. **Тест** [CloudCodeFontTest.kt](../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudCodeFontTest.kt):
   проверка кольца у строки «Ждём подтверждения» переведена на `WaitingSpinner(spinning = false)` (раньше —
   токен `PlasmaOnboarding.Spinner` в исходнике панели).
4. **Реестр** [shared-components.md](../shared-components.md): компонент `WaitingSpinner` добавлен в раздел
   «Состояния и скелетоны»; дубль п.2 («Спиннеры, нарисованные на `Canvas`») убран, п.3 перенумерован в п.2.

## Проверки

| Проверка | Команда | Результат |
| --- | --- | --- |
| Гейт (юнит + сборка + lint + androidTest-компиляция) | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | BUILD SUCCESSFUL in 2m 15s, exit 0, 2026-12-15; 231 задач |
| Тест литералов/токенов | в составе `./gradlew test` (`DesignTokensCheckTest`) | зелёный |
| Тест кольца входа по коду | в составе `./gradlew test` (`CloudCodeFontTest`) | зелёный |
| Кадр «до» (базовый код) | эмулятор tv34, `emulator-5632`, `install -r before.apk`, навигация D-pad: Настройки → Phone remote → кольцо сопряжения | [remote-before.png](SPINNER-COMPONENT-remote-before.png), кроп [ring-before.png](SPINNER-COMPONENT-ring-before.png) |
| Кадр «после» (ветка) | тот же эмулятор, `install -r after.apk`, тот же экран | [remote-after.png](SPINNER-COMPONENT-remote-after.png), crop [ring-after.png](SPINNER-COMPONENT-ring-after.png) |
| Остановка эмулятора | `adb -s emulator-5632 emu kill` | «OK: killing emulator, bye bye», `adb devices` пуст |

APK «до» собран из базового кода (`git stash`, `:app-tv:assembleDebug`, exit 0, 15s), APK «после» — из кода
ветки (сборка гейта). Эмулятор: tv34, Android TV 34 x86, emulator 37.2.13.0, headless (`-no-window`): на хосте
нет Qt wayland-плагина, окно не поднялось (первый запуск — exit 134); скриншоты через `screencap` работают.
Кольцо на кадрах — статичный вариант (сопряжение): до — трек white@20% (`PlasmaScrim.Track`), обводка butt;
после — трек `surface4`, обводка round (выравнивание на один эталон, допуск задачи). Вращающийся вариант
(онбординг, шаг 4) на кадрах не снят — см. «Не проверено».

## Не проверено

- Физический ТВ — → A02, не проверено; эмулятор не подтверждает аппаратную приёмку.
- Вращающийся спиннер шага 4 онбординга на эмуляторе не снят: онбординг на AVD уже завершён, а спиннер поиска
  транзитный (пока идёт автопоиск); кадр «до/после» снят на статичном кольце сопряжения — одном из трёх
  заменённых мест. Поведение вращения — по коду компонента (тот же `rememberInfiniteTransition`, что был в
  `OnboardingTorrent`), не подтверждено кадром.
- «Меньше анимаций» на эмуляторе не переключалось (статичная дуга при reduced motion — по коду).

## Версии

JDK 21, Gradle 9.9.1, emulator 37.2.13.0 (build_id 16740729), Android TV 34 x86 (`tv34`), ImageMagick 7 (кропы).

## Риски и оставшиеся вопросы

- Статичные кольца (вход по коду, сопряжение) выровнены на эталон вращающегося спиннера: трек `white@20%` →
  `surface4`, обводка butt → round. На 11 dp различие тонкое (кадры-кропы); это выравнивание на один эталон,
  разрешённое задачей, не смена вида по существу.
- `spinning = false` сохранён параметром намеренно: 27-ui-performance запрещает бесконечные анимации без замера
  на экранах у бюджета GPU; комментарии «does not spin (27-ui-performance)» в коде сохранены.

## Изменённые файлы

- `ui/design/src/main/kotlin/app/plasmatv/design/Spinner.kt` — новый компонент `WaitingSpinner`.
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt` — `WaitingRing` убран, `WaitingSpinner(spinning = false)`.
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/RemoteSection.kt` — кольцо `PairingTimer` → `WaitingSpinner(spinning = false)`.
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt` — `Spinner` убран, `WaitingSpinner()`.
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudCodeFontTest.kt` — проверка кольца на общий компонент.
- `docs/agents/shared-components.md` — компонент в реестре, дубль п.2 убран.
- `docs/agents/reports/SPINNER-COMPONENT.md` и кадры `SPINNER-COMPONENT-remote-{before,after}.png`,
  `SPINNER-COMPONENT-ring-{before,after}.png` — этот отчёт.