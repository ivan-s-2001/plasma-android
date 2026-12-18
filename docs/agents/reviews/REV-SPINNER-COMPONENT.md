# REV-SPINNER-COMPONENT — ревью общего спиннера ожидания

- **Ветка:** `q-spinner-component` (коммит `4bfc4b0d`, база `main` `85f64c71`)
- **Отчёт автора:** [SPINNER-COMPONENT.md](../reports/SPINNER-COMPONENT.md)
- **Дата ревью:** 2026-12-15

## 1. Вердикт

**`merge`** — все критерии приёмки выполнены, литералов вне токенов и оставшихся `drawArc`-спиннеров в `app-tv` нет, гейт (`:ui:design:test`, `:app-tv:testDebugUnitTest`, `:app-tv:lintDebug`) зелёный, скриншоты сопряжения подтверждают соответствие эталону.

## 2. Критерии приёмки

| Пункт контракта | Статус | Где |
| --- | --- | --- |
| `WaitingSpinner` в `:ui:design` на токенах, без литералов | Выполнено | [Spinner.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Spinner.kt):25–37, [Tokens.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt):225 |
| `CloudAuthorizationPanel` использует `WaitingSpinner` | Выполнено | [CloudAuthorizationPanel.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt):145 |
| `RemoteSection` (`PairingTimer`) использует `WaitingSpinner` | Выполнено | [RemoteSection.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/RemoteSection.kt):281 |
| `OnboardingTorrent` использует `WaitingSpinner` | Выполнено | [OnboardingTorrent.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingTorrent.kt):232 |
| `drawArc`-спиннеров в `app-tv` не осталось (`grep`) | Выполнено | `grep -rn "drawArc" app-tv/` — 0 совпадений |
| Вращение уважает «Меньше анимаций» (`LocalReducedMotion`) | Выполнено | [Spinner.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Spinner.kt):26 |
| Статичный режим (`spinning = false`) не крутится | Выполнено | [Spinner.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Spinner.kt):26–33 |
| Вид совпадает с эталоном онбординга | Выполнено | [Spinner.kt](../../../ui/design/src/main/kotlin/app/plasmatv/design/Spinner.kt):30–34, [SPINNER-COMPONENT-ring-after.png](../reports/SPINNER-COMPONENT-ring-after.png) |
| Реестр общих компонентов обновлён | Выполнено | [shared-components.md](../shared-components.md):44, 104–105 |

## 3. Находки

Блокирующих находок (P0/P1) и дефектов уровня P2/P3 не выявлено.

## 4. Прогоны

| Проверка | Команда | Код выхода | Время | Ключевой вывод |
| --- | --- | --- | --- | --- |
| Гейт (тесты и lint) | `./gradlew :ui:design:test :app-tv:testDebugUnitTest :app-tv:lintDebug` | 0 | 55s | `BUILD SUCCESSFUL`, 150 задач (69 выполнено, 81 из кеша) |
| Поиск `drawArc` в `app-tv` | `grep -rn "drawArc" app-tv/` | 1 (пусто) | <1s | 0 совпадений |
| Поиск Compose `Canvas` в `app-tv/src/main` | `grep -rn "Canvas(" app-tv/src/main/` | 0 | <1s | Единственное совпадение — `android.graphics.Canvas` в `Backdrop.kt:64` |
| Поиск `WaitingSpinner` | `grep -rn "WaitingSpinner" app-tv/ ui/design/` | 0 | <1s | Объявлен в `Spinner.kt:25`, вызван в 3 экранах и проверен в `CloudCodeFontTest.kt` |

## 5. Мутации

Для самого `WaitingSpinner` Compose UI-тесты отсутствуют (`ui/design/src/test` нет), поэтому мутационный прогон на рендер/анимацию спиннера не выполнялся. Существующие JVM-тесты (`CloudCodeFontTest`, `DesignTokensCheckTest`) проверяют исходный код статически.

## 6. Визуальная проверка

Сравнены кадры автора [SPINNER-COMPONENT-remote-before.png](../reports/SPINNER-COMPONENT-remote-before.png) и [SPINNER-COMPONENT-remote-after.png](../reports/SPINNER-COMPONENT-remote-after.png), а также кропы [SPINNER-COMPONENT-ring-before.png](../reports/SPINNER-COMPONENT-ring-before.png) и [SPINNER-COMPONENT-ring-after.png](../reports/SPINNER-COMPONENT-ring-after.png) (экран настроек → `Phone remote`, статичный вариант в `PairingTimer`):
- Кольцо 11 dp (`PlasmaOnboarding.Spinner`) с обводкой 1.5 dp (`PlasmaOnboarding.SpinnerStroke`) расположено на прежнем месте слева от `Pairing is open · 1:56`, выравнивание по вертикали и отступ не изменились.
- Дуга 90° цвета `Plasma` в верхней правой четверти (`-90°..0°`) на треке `Surface4` со скруглёнными концами (`StrokeCap.Round`) соответствует эталону онбординга; артефактов, обрезки или наложений нет.

## 7. Честность отчёта автора

| Заявление автора | Факт |
| --- | --- |
| Все 3 места в `app-tv` переведены на `WaitingSpinner`, `drawArc` в `app-tv/src/main` не осталось | Подтверждено `grep` и просмотром диффа |
| Литералы `.dp`/`Color(0x…)` не добавлены | Подтверждено чтением `Spinner.kt` и `DesignTokensCheckTest` |
| Вращающийся спиннер (онбординг шаг 4) и `LocalReducedMotion` на эмуляторе не снимались | Честно указано в разделе «Не проверено» отчёта |

## 8. Вопросы и вне объёма

- **Вне объёма:** оставшиеся `drawArc` в `ui/design/src/main/kotlin/app/plasmatv/design/Watch.kt` (прогресс просмотра) и `Player.kt` (кольцо шага и прогресс плеера) — не спиннеры неопределённого ожидания.

## 9. Что не проверено

- Живое поведение вращения `WaitingSpinner()` в онбординге (шаг 4) и переключение режима «Меньше анимаций» в рантайме на эмуляторе/ТВ (эмулятор в ревью не запускался; физические ТВ не трогались, → A02).
