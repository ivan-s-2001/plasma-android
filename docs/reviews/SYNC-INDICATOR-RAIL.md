# SYNC-INDICATOR-RAIL — индикатор синхронизации в верхней части бокового меню (переделка макетов)

> **Дата:** 2026-12-16 · **Основание:** решение владельца 2026-12-16 (см. [SYNC-FRESHNESS-MOCKUPS](SYNC-FRESHNESS-MOCKUPS.md), [11-decisions](../11-decisions.md)) · **Статус:** макеты переделаны, код не изменялся

## Что сделано

1. **Плашка в правом нижнем углу убрана** из макетов `sync-indicator-home.html`, `sync-indicator-catalog.html`, `sync-indicator-details.html`, `sync-indicator-done.html`, `sync-indicator-failed.html` (она перекрывала названия карточек в каталоге и постеры ряда на главной; низ меню занят профилем — ДС 8.20).
2. **Индикатор — в верхней части бокового меню, под логотипом** (геометрия rail — из ДС 7.1 и `home-menu-open.html`):
   - **Свёрнутый rail:** спиннер `~16 dp` (`WaitingSpinner` из `:ui:design`, кольцо `surface4` + дуга `plasma`) по центру колонки rail под знаком «P»; место под логотипом пустое, пункты меню не сдвигаются (проверено по макетам), индикатор не получает фокус.
   - **Раскрытый rail (новый макет `sync-indicator-menu-open.html` на основе `home-menu-open.html`):** строка под словом «plasma» — спиннер `12 dp` + «Синхронизация…» (`caption` `textSecondary`); пункты меню на месте.
   - **«Обновлено»** (`sync-indicator-done.html`): галочка `success` на месте спиннера в свёрнутом rail, показывается 1.5–2 с, затем пусто; текст «Обновлено» — только в раскрытом rail (в свёрнутом колонка 72 dp, текст не помещается).
   - **«Нет связи с облаком»** (`sync-indicator-failed.html`): тихий значок `cloud_off` `textTertiary` на месте спиннера, 3 с, только если «Синхронизация…» уже была видна; текст — только в раскрытом rail.
3. **Экраны с rail** (сверено с кодом `PlasmaShell` / `NavRail`): Главная, Каталог, Поиск, Избранное, История, Карточка, Настройки; Раздачи — только пока виден список раздач (`SourcesScreen`: состояния «файлы», «ошибка», «пусто без автозапуска»); во время плеера и при уходе в плеер rail скрыт (`showSourcesRail`). На экранах без rail (плеер) индикатора нет. Перечислено в ДС 7.8.
4. **Документы:**
   - [ДС §7.8](../design/18-design-system.md#78-индикатор-синхронизации-и-блок-обновляем-данные) — место индикатора переписано точечно (было: плашка в правом нижнем углу поверх экранов); состояния и задержки сохранены; список макетов дополнен `sync-indicator-menu-open.html`.
   - [ДС §7.1](../design/18-design-system.md#71-navrail) — одна строка-ссылка: индикатор в верхней части rail под логотипом, не фокусируется, не сдвигает пункты.
   - [ДС §9](../design/18-design-system.md#9-макеты) — описания макетов обновлены, добавлен `sync-indicator-menu-open.html`; тот же список добавлен в канонический [index.html](../design/design/screens/index.html) (раньше синхронные макеты там отсутствовали).
   - [SYNC-FRESHNESS-MOCKUPS.md](SYNC-FRESHNESS-MOCKUPS.md) — пометка: раздел 1 и скриншоты исторические, решение владельца 2026-12-16.
   - Блок «Обновляем данные…» внутри «Рекомендуем вам» / «Для вас» остался как в макетах (не изменялся).

## Скриншоты

Команда (ДС §9): `/opt/google/chrome/google-chrome --headless --disable-gpu --window-size=1920,1080 --screenshot=... <файл>.html` — exit 0 для всех шести файлов, 2026-12-16.

### Главная — спиннер в свёрнутом rail + блок «Обновляем данные…»
![Главная — спиннер в rail](SYNC-INDICATOR-RAIL/sync-indicator-home.png)
Файл: [sync-indicator-home.html](../design/design/screens/sync-indicator-home.html)

### Каталог «Для вас» — блок «Обновляем данные…» + спиннер в свёрнутом rail
![Каталог — спиннер в rail](SYNC-INDICATOR-RAIL/sync-indicator-catalog.png)
Файл: [sync-indicator-catalog.html](../design/design/screens/sync-indicator-catalog.html)

### Карточка фильма — спиннер в свёрнутом rail
![Карточка — спиннер в rail](SYNC-INDICATOR-RAIL/sync-indicator-details.png)
Файл: [sync-indicator-details.html](../design/design/screens/sync-indicator-details.html)

### Главная с раскрытым меню — строка «Синхронизация…» под логотипом
![Меню открыто — строка синхронизации в rail](SYNC-INDICATOR-RAIL/sync-indicator-menu-open.png)
Файл: [sync-indicator-menu-open.html](../design/design/screens/sync-indicator-menu-open.html)

### Состояние «Обновлено» — галочка в свёрнутом rail
![Обновлено — галочка в rail](SYNC-INDICATOR-RAIL/sync-indicator-done.png)
Файл: [sync-indicator-done.html](../design/design/screens/sync-indicator-done.html)

### Тихое состояние «Нет связи с облаком» — значок в свёрнутом rail
![Нет связи — значок в rail](SYNC-INDICATOR-RAIL/sync-indicator-failed.png)
Файл: [sync-indicator-failed.html](../design/design/screens/sync-indicator-failed.html)

## Проверки

- **Рендер (2026-12-16):** headless Chrome, exit 0 на всех 6 макетах; визуально: индикатор под логотипом, не перекрывает контент, пункты меню не сдвигаются, состояний наложений нет.
- **Не проверялось:** живое поведение в Compose (размещение спиннера в `NavRail`, анимации, бюджет кадров на `tv34` и физическом ТВ — «→ A02, не проверено»); код приложения не изменялся.

## Изменённые файлы

- [docs/design/design/screens/sync-indicator-home.html](../design/design/screens/sync-indicator-home.html)
- [docs/design/design/screens/sync-indicator-catalog.html](../design/design/screens/sync-indicator-catalog.html)
- [docs/design/design/screens/sync-indicator-details.html](../design/design/screens/sync-indicator-details.html)
- [docs/design/design/screens/sync-indicator-done.html](../design/design/screens/sync-indicator-done.html)
- [docs/design/design/screens/sync-indicator-failed.html](../design/design/screens/sync-indicator-failed.html)
- [docs/design/design/screens/sync-indicator-menu-open.html](../design/design/screens/sync-indicator-menu-open.html) (новый)
- [docs/design/design/screens/index.html](../design/design/screens/index.html)
- [docs/design/18-design-system.md](../design/18-design-system.md) (§7.1, §7.8, §9)
- [docs/reviews/SYNC-FRESHNESS-MOCKUPS.md](SYNC-FRESHNESS-MOCKUPS.md) (пометка)
- `docs/reviews/SYNC-INDICATOR-RAIL/` — 6 PNG + этот отчёт