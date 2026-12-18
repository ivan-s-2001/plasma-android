# Аудит документации — 2026-11-29
Статус: черновик аудита. Автор: codex gpt-6.1-sol.

## 1. Сводка (≤15 строк)
- Инвентарь: 42 входных файлов; экранные HTML не читались, кроме index.
- 28 расхождения/противоречия, 12 тем-дублей, 41 битая относительная ссылка.
- Макетов 106, а не 21; +85 (список каталога и index.html:7).
- Эталон D1 расходится с отменой шифрования и удалением LAN в реестре 23.11; требуется уточнение.
- A15 теряется в барьерах R1; A07/A17/A18/A19 имеют устаревшие статусы; поиск всё ещё описан вкладками.
- D7, QuickJS из D8 и правило малых диффов D10 в документах не найдены.
- AVD/Google TV, 4K HDR не подтверждают медиаматрицу Google TV, 4K HDR, A02 остаётся открытой (11-decisions.md:42).
- Код проверялся только поиском имён и include; Gradle, эмулятор и внешние сервисы не запускались.
- На старте уже были untracked node_modules/, package.json, pnpm-lock.yaml; их не менять ради чистоты.

## 2. Инвентарь
Обозначения ниже: 01…32 без пути означают соответствующий docs/NN-*.md; DS — docs/design/18-design-system.md; index — docs/design/design/screens/index.html; effects-audit — docs/design/effects-audit.md; checks/profiles — docs/checks/profiles/README.md. В диапазонах приведены включённые строки исходного файла, не строки аудита.


Даты и hash получены git log по каждому пути. Дата коммита не равна дате принятия. JSON — только верхние ключи; Gradle — только include.

| Файл | Строк | Посл. коммит | Назначение (≤12 слов) | Актуальность: актуален/частично/устарел/история | Действие: оставить/переписать/слить в X/в архив/удалить |
| --- | ---: | --- | --- | --- | --- |
| README.md | 65 | 2026-11-27 2ce5111 | Вход в проект и сборка | частично | переписать |
| AGENTS.md | 37 | 2026-11-25 068d6f6 | Общие правила агентов | частично | переписать |
| CLAUDE.md | 69 | 2026-11-26 374e60b | Правила Claude и scope | частично | переписать |
| docs/01-product.md | 54 | 2026-11-26 374e60b | Продуктовые требования и границы | частично | переписать |
| docs/02-research.md | 117 | 2026-11-25 71acba7 | Исследования аналогов | история | в архив |
| docs/03-stack.md | 76 | 2026-11-25 068d6f6 | Стек, версии и ADR | частично | переписать |
| docs/04-architecture.md | 149 | 2026-11-25 068d6f6 | Компоненты, модели и контракты | частично | переписать |
| docs/05-tv-ux.md | 68 | 2026-11-26 831b877 | TV сценарии и внешний плеер | частично | переписать |
| docs/06-torrents.md | 134 | 2026-11-26 1975700 | Поиск и торрентные сессии | частично | переписать |
| docs/07-extensions.md | 29 | 2026-11-20 1a6bdf8 | Будущие расширения | частично | переписать |
| docs/08-jellyfin.md | 21 | 2026-11-16 e5780a2 | Будущая интеграция Jellyfin | частично | переписать |
| docs/09-quality.md | 42 | 2026-11-26 374e60b | Критерии качества и релиза | частично | переписать |
| docs/10-roadmap.md | 66 | 2026-11-26 374e60b | Этапы и статусы | частично | переписать |
| docs/11-decisions.md | 210 | 2026-11-26 1975700 | Решения и открытые вопросы | частично | переписать |
| docs/12-agent-work.md | 62 | 2026-11-27 2ce5111 | Задачи и зависимости | частично | переписать |
| docs/13-home-design.md | 91 | 2026-11-17 23c05ed | Исходный визуальный ориентир главной | история | в архив |
| docs/14-sync.md | 193 | 2026-11-25 6553ac3 | Концепция синхронизации | частично | переписать |
| docs/15-phone-remote.md | 106 | 2026-11-25 6553ac3 | Протокол телефонного приложения | частично | переписать |
| docs/16-reference-torrstream.md | 51 | 2026-11-24 b988a30 | Референс TorrStream и лицензии | история | в архив |
| docs/17-ui-checks.md | 357 | 2026-11-26 831b877 | Хронология UI и playback проверок | история | в архив |
| docs/19-design-implementation.md | 478 | 2026-11-25 262a6c7 | Хронология внедрения дизайна | история | в архив |
| docs/20-nuvio-carousel-reference.md | 53 | 2026-11-17 23c05ed | Референс и проверки карусели | история | в архив |
| docs/21-sync-research.md | 107 | 2026-11-22 d8e6c7b | Историческое исследование sync | история | в архив |
| docs/22-sync-contract.md | 148 | 2026-11-27 2ce5111 | Контракт данных и wire sync | частично | переписать |
| docs/23-lan-sync-checks.md | 86 | 2026-11-23 9cc6899 | Архив проверок LAN | история | в архив |
| docs/24-sync-runtime.md | 23 | 2026-11-24 9a10658 | Планировщик sync | частично | переписать |
| docs/25-navigation.md | 131 | 2026-11-24 4c610e7 | Маршруты и области фокуса | частично | переписать |
| docs/26-google-oauth.md | 107 | 2026-11-24 9a10658 | Google OAuth и проверки | частично | переписать |
| docs/27-ui-performance.md | 170 | 2026-11-23 59efd9f | UI производительность и измерения | частично | переписать |
| docs/28-sync-provider-api.md | 111 | 2026-11-23 9cc6899 | API sync провайдеров | частично | переписать |
| docs/29-recommendations.md | 176 | 2026-11-25 71acba7 | Рекомендации и алгоритм | частично | переписать |
| docs/30-profiles.md | 83 | 2026-11-26 cb5088b | Профили и онбординг | частично | переписать |
| docs/31-embedded-search.md | 304 | 2026-11-26 374e60b | Исследование автономного поиска | история | в архив |
| docs/32-search-plan.md | 170 | 2026-11-27 2ce5111 | Несколько поисковых серверов | частично | переписать |
| docs/design/18-design-system.md | 715 | 2026-11-26 1975700 | Визуальные правила и экраны | частично | переписать |
| docs/design/README.md | 8 | 2026-11-23 4fdd684 | Упаковка дизайн-пакета | частично | переписать |
| docs/design/effects-audit.md | 66 | 2026-11-24 c551264 | Исторический аудит эффектов | история | в архив |
| docs/design/brand/README.md | 29 | 2026-11-17 23c05ed | Бренд-ассеты | частично | переписать |
| docs/design/tokens/plasma-tokens.json | 274 | 2026-11-23 4fdd684 | Верхний уровень токенов | актуален | оставить |
| docs/checks/profiles/README.md | 40 | 2026-11-25 6553ac3 | Приёмка профилей | история | в архив |
| settings.gradle.kts | 36 | 2026-11-23 9cc6899 | Включённые Gradle модули | актуален | оставить |
| docs/design/design/screens/index.html | 7 | 2026-11-26 cb5088b | Указатель экранов | актуален | оставить |

## 3. Карточки файлов

### README.md
- Назначение: Вход в проект и сборка (README.md:1).
- Устаревшее (строка → почему): 5 → C12: Шапка README отстала от реализации и собственной инструкции сборки.
- Дубли с: AGENTS.md, CLAUDE.md, docs/01-product.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/10-roadmap.md, docs/11-decisions.md, docs/12-agent-work.md, docs/31-embedded-search.md, docs/32-search-plan.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C12 README.md:5 ↔ docs/04-architecture.md:134; C16 docs/09-quality.md:42 ↔ README.md:16.
- Открытые вопросы внутри файла (строки): 41.

### AGENTS.md
- Назначение: Общие правила агентов (AGENTS.md:1).
- Устаревшее (строка → почему): 24 → C02: Первая цитата запрещает развитие, но не утверждает наличие: расхождение именно с эталоном D1.
- Дубли с: CLAUDE.md, README.md, docs/01-product.md, docs/04-architecture.md, docs/09-quality.md, docs/10-roadmap.md, docs/11-decisions.md, docs/12-agent-work.md, docs/15-phone-remote.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/27-ui-performance.md, docs/design/18-design-system.md, docs/design/effects-audit.md.
- Противоречия (строка ↔ файл:строка): C02 AGENTS.md:24 ↔ docs/23-lan-sync-checks.md:3.
- Открытые вопросы внутри файла (строки): 10.

### CLAUDE.md
- Назначение: Правила Claude и scope (CLAUDE.md:1).
- Устаревшее (строка → почему): 42 → C23: Текущая инструкция устарела; ранние датированные отчёты сохраняются историей.
- Дубли с: AGENTS.md, README.md, docs/01-product.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/09-quality.md, docs/10-roadmap.md, docs/11-decisions.md, docs/12-agent-work.md, docs/15-phone-remote.md, docs/16-reference-torrstream.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C04 docs/12-agent-work.md:32 ↔ CLAUDE.md:34; C11 docs/16-reference-torrstream.md:32 ↔ CLAUDE.md:67; C23 CLAUDE.md:42 ↔ docs/16-reference-torrstream.md:50; C24 docs/03-stack.md:66 ↔ CLAUDE.md:21.
- Открытые вопросы внутри файла (строки): 32, 44.

### docs/01-product.md
- Назначение: Продуктовые требования и границы (docs/01-product.md:1).
- Устаревшее (строка → почему): 33 → C13: Устаревший статус A18/A19.
- Дубли с: AGENTS.md, CLAUDE.md, README.md, docs/04-architecture.md, docs/08-jellyfin.md, docs/10-roadmap.md, docs/11-decisions.md, docs/12-agent-work.md, docs/15-phone-remote.md, docs/22-sync-contract.md, docs/30-profiles.md, docs/checks/profiles/README.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C13 docs/01-product.md:33 ↔ docs/32-search-plan.md:3.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/02-research.md
- Назначение: Исследования аналогов (docs/02-research.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/10-roadmap.md, docs/11-decisions.md, docs/22-sync-contract.md, docs/29-recommendations.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/03-stack.md
- Назначение: Стек, версии и ADR (docs/03-stack.md:1).
- Устаревшее (строка → почему): 15 → C01: Эталон поддержан стеком; запись владельца 23.11 отменяет его. Не выбирать версию.; 66 → C24: Реализация не заменяет основание принятия ADR; восстановить основание, не назначать автоматически.
- Дубли с: docs/04-architecture.md, docs/07-extensions.md, docs/09-quality.md, docs/11-decisions.md, docs/14-sync.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md, settings.gradle.kts.
- Противоречия (строка ↔ файл:строка): C01 docs/03-stack.md:15 ↔ docs/22-sync-contract.md:5; C24 docs/03-stack.md:66 ↔ CLAUDE.md:21.
- Открытые вопросы внутри файла (строки): 5, 20, 76.

### docs/04-architecture.md
- Назначение: Компоненты, модели и контракты (docs/04-architecture.md:1).
- Устаревшее (строка → почему): 86 → C05: Срок в архитектуре устарел.; 63 → C07: Адаптер не равен вкладке UI.
- Дубли с: AGENTS.md, CLAUDE.md, README.md, docs/01-product.md, docs/03-stack.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/07-extensions.md, docs/08-jellyfin.md, docs/09-quality.md, docs/10-roadmap.md, docs/11-decisions.md, docs/12-agent-work.md, docs/14-sync.md, docs/15-phone-remote.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md, docs/31-embedded-search.md, docs/32-search-plan.md, docs/design/18-design-system.md, settings.gradle.kts.
- Противоречия (строка ↔ файл:строка): C05 docs/04-architecture.md:86 ↔ docs/15-phone-remote.md:3; C07 docs/04-architecture.md:63 ↔ docs/32-search-plan.md:100; C12 README.md:5 ↔ docs/04-architecture.md:134.
- Открытые вопросы внутри файла (строки): 29.

### docs/05-tv-ux.md
- Назначение: TV сценарии и внешний плеер (docs/05-tv-ux.md:1).
- Устаревшее (строка → почему): 15 → C06: Нормативный сценарий отстал от решения 26.11.; 64 → C08: Не смешивать merge с первоначальной заменой набора.; 3 → C22: Шапка UX не обновлена.
- Дубли с: CLAUDE.md, README.md, docs/04-architecture.md, docs/06-torrents.md, docs/09-quality.md, docs/13-home-design.md, docs/16-reference-torrstream.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/20-nuvio-carousel-reference.md, docs/25-navigation.md, docs/31-embedded-search.md, docs/32-search-plan.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C06 docs/05-tv-ux.md:15 ↔ docs/06-torrents.md:5; C08 docs/05-tv-ux.md:64 ↔ docs/14-sync.md:77; C22 docs/05-tv-ux.md:3 ↔ docs/design/18-design-system.md:3.
- Открытые вопросы внутри файла (строки): 66.

### docs/06-torrents.md
- Назначение: Поиск и торрентные сессии (docs/06-torrents.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: CLAUDE.md, README.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/09-quality.md, docs/16-reference-torrstream.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/31-embedded-search.md, docs/32-search-plan.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C06 docs/05-tv-ux.md:15 ↔ docs/06-torrents.md:5.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/07-extensions.md
- Назначение: Будущие расширения (docs/07-extensions.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, settings.gradle.kts.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/08-jellyfin.md
- Назначение: Будущая интеграция Jellyfin (docs/08-jellyfin.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/01-product.md, docs/04-architecture.md, docs/10-roadmap.md, docs/12-agent-work.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): 7.

### docs/09-quality.md
- Назначение: Критерии качества и релиза (docs/09-quality.md:1).
- Устаревшее (строка → почему): 42 → C16: Bootstrap и build-система уже существуют.
- Дубли с: AGENTS.md, CLAUDE.md, docs/03-stack.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/11-decisions.md, docs/14-sync.md, docs/16-reference-torrstream.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/27-ui-performance.md, docs/28-sync-provider-api.md, docs/design/18-design-system.md, docs/design/effects-audit.md.
- Противоречия (строка ↔ файл:строка): C16 docs/09-quality.md:42 ↔ README.md:16.
- Открытые вопросы внутри файла (строки): 7.

### docs/10-roadmap.md
- Назначение: Этапы и статусы (docs/10-roadmap.md:1).
- Устаревшее (строка → почему): 3 → C03: Релизный барьер не учитывает обязательный телефон.; 24 → C10: Удалённая технология осталась зависимостью R1.S.; 50 → C14: Не разделены реализация и оставшаяся аппаратная приёмка.; 62 → C15: Сверка roadmap устарела.; 43 → C25: Статус «нет» и шаг поиска отстали от реализации и пятишаговой спецификации.; 49 → C26: Есть частичная реализация и проверка смены профиля; полная аппаратная приёмка не доказана.; 66 → C27: Общее утверждение roadmap отстало от физических проверок, но они не закрывают Google TV, 4K HDR A02.
- Дубли с: AGENTS.md, CLAUDE.md, README.md, docs/01-product.md, docs/02-research.md, docs/04-architecture.md, docs/08-jellyfin.md, docs/11-decisions.md, docs/12-agent-work.md, docs/15-phone-remote.md, docs/22-sync-contract.md, docs/29-recommendations.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C03 docs/10-roadmap.md:3 ↔ docs/15-phone-remote.md:3; C10 docs/10-roadmap.md:24 ↔ docs/11-decisions.md:17; C14 docs/10-roadmap.md:50 ↔ docs/29-recommendations.md:3; C15 docs/10-roadmap.md:62 ↔ docs/32-search-plan.md:3; C25 docs/10-roadmap.md:43 ↔ docs/30-profiles.md:68; C26 docs/10-roadmap.md:49 ↔ docs/checks/profiles/README.md:12; C27 docs/10-roadmap.md:66 ↔ docs/17-ui-checks.md:183.
- Открытые вопросы внутри файла (строки): 3, 54, 64.

### docs/11-decisions.md
- Назначение: Решения и открытые вопросы (docs/11-decisions.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: AGENTS.md, CLAUDE.md, README.md, docs/01-product.md, docs/02-research.md, docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/10-roadmap.md, docs/12-agent-work.md, docs/14-sync.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md, docs/29-recommendations.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C10 docs/10-roadmap.md:24 ↔ docs/11-decisions.md:17; C18 docs/14-sync.md:181 ↔ docs/11-decisions.md:130; C21 docs/design/effects-audit.md:22 ↔ docs/11-decisions.md:156.
- Открытые вопросы внутри файла (строки): 17, 25, 28, 75, 125, 196.

### docs/12-agent-work.md
- Назначение: Задачи и зависимости (docs/12-agent-work.md:1).
- Устаревшее (строка → почему): 32 → C04: Порядок работы не обновлён.
- Дубли с: AGENTS.md, CLAUDE.md, README.md, docs/01-product.md, docs/04-architecture.md, docs/08-jellyfin.md, docs/10-roadmap.md, docs/11-decisions.md, docs/15-phone-remote.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C04 docs/12-agent-work.md:32 ↔ CLAUDE.md:34.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/13-home-design.md
- Назначение: Исходный визуальный ориентир главной (docs/13-home-design.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/05-tv-ux.md, docs/19-design-implementation.md, docs/20-nuvio-carousel-reference.md, docs/25-navigation.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): 65.

### docs/14-sync.md
- Назначение: Концепция синхронизации (docs/14-sync.md:1).
- Устаревшее (строка → почему): 181 → C18: Перечислить актуальные политики, убрать ссылку на неизвестное задание.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/11-decisions.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md.
- Противоречия (строка ↔ файл:строка): C08 docs/05-tv-ux.md:64 ↔ docs/14-sync.md:77; C09 docs/19-design-implementation.md:27 ↔ docs/14-sync.md:9; C18 docs/14-sync.md:181 ↔ docs/11-decisions.md:130.
- Открытые вопросы внутри файла (строки): 9, 47, 144.

### docs/15-phone-remote.md
- Назначение: Протокол телефонного приложения (docs/15-phone-remote.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: AGENTS.md, CLAUDE.md, docs/01-product.md, docs/04-architecture.md, docs/10-roadmap.md, docs/12-agent-work.md, docs/22-sync-contract.md, docs/30-profiles.md, docs/checks/profiles/README.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C03 docs/10-roadmap.md:3 ↔ docs/15-phone-remote.md:3; C05 docs/04-architecture.md:86 ↔ docs/15-phone-remote.md:3.
- Открытые вопросы внутри файла (строки): 3, 52, 53, 97.

### docs/16-reference-torrstream.md
- Назначение: Референс TorrStream и лицензии (docs/16-reference-torrstream.md:1).
- Устаревшее (строка → почему): 32 → C11: Не помечено как принятое после 24.11; противоречит D11.
- Дубли с: CLAUDE.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/09-quality.md, docs/17-ui-checks.md, docs/19-design-implementation.md.
- Противоречия (строка ↔ файл:строка): C11 docs/16-reference-torrstream.md:32 ↔ CLAUDE.md:67; C23 CLAUDE.md:42 ↔ docs/16-reference-torrstream.md:50.
- Открытые вопросы внутри файла (строки): 32, 33.

### docs/17-ui-checks.md
- Назначение: Хронология UI и playback проверок (docs/17-ui-checks.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: AGENTS.md, CLAUDE.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/09-quality.md, docs/16-reference-torrstream.md, docs/19-design-implementation.md, docs/27-ui-performance.md, docs/design/18-design-system.md, docs/design/effects-audit.md.
- Противоречия (строка ↔ файл:строка): C27 docs/10-roadmap.md:66 ↔ docs/17-ui-checks.md:183.
- Открытые вопросы внутри файла (строки): 66, 88, 148, 150.

### docs/19-design-implementation.md
- Назначение: Хронология внедрения дизайна (docs/19-design-implementation.md:1).
- Устаревшее (строка → почему): 27 → C09: Исторический отчёт содержит действующее на вид указание.
- Дубли с: AGENTS.md, CLAUDE.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/09-quality.md, docs/13-home-design.md, docs/16-reference-torrstream.md, docs/17-ui-checks.md, docs/20-nuvio-carousel-reference.md, docs/25-navigation.md, docs/27-ui-performance.md, docs/design/18-design-system.md, docs/design/effects-audit.md.
- Противоречия (строка ↔ файл:строка): C09 docs/19-design-implementation.md:27 ↔ docs/14-sync.md:9.
- Открытые вопросы внутри файла (строки): 411, 435.

### docs/20-nuvio-carousel-reference.md
- Назначение: Референс и проверки карусели (docs/20-nuvio-carousel-reference.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/05-tv-ux.md, docs/13-home-design.md, docs/19-design-implementation.md, docs/25-navigation.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/21-sync-research.md
- Назначение: Историческое исследование sync (docs/21-sync-research.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/11-decisions.md, docs/14-sync.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): 9, 69, 75.

### docs/22-sync-contract.md
- Назначение: Контракт данных и wire sync (docs/22-sync-contract.md:1).
- Устаревшее (строка → почему): 118 → C20: Версия в контракте не датирована как историческая.; 112 → C28: Клиент уже зарегистрирован для live negative/positive challenge; пользовательский grant по-прежнему не подтверждён.
- Дубли с: docs/01-product.md, docs/02-research.md, docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/10-roadmap.md, docs/11-decisions.md, docs/14-sync.md, docs/15-phone-remote.md, docs/21-sync-research.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md, docs/29-recommendations.md, docs/30-profiles.md, docs/checks/profiles/README.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C01 docs/03-stack.md:15 ↔ docs/22-sync-contract.md:5; C17 docs/28-sync-provider-api.md:70 ↔ docs/22-sync-contract.md:93; C20 docs/22-sync-contract.md:118 ↔ docs/30-profiles.md:55; C28 docs/22-sync-contract.md:112 ↔ docs/26-google-oauth.md:107.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/23-lan-sync-checks.md
- Назначение: Архив проверок LAN (docs/23-lan-sync-checks.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/11-decisions.md, docs/14-sync.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md.
- Противоречия (строка ↔ файл:строка): C02 AGENTS.md:24 ↔ docs/23-lan-sync-checks.md:3.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/24-sync-runtime.md
- Назначение: Планировщик sync (docs/24-sync-runtime.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/11-decisions.md, docs/14-sync.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/25-navigation.md
- Назначение: Маршруты и области фокуса (docs/25-navigation.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/05-tv-ux.md, docs/13-home-design.md, docs/19-design-implementation.md, docs/20-nuvio-carousel-reference.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): 47, 71.

### docs/26-google-oauth.md
- Назначение: Google OAuth и проверки (docs/26-google-oauth.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/11-decisions.md, docs/14-sync.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/28-sync-provider-api.md.
- Противоречия (строка ↔ файл:строка): C28 docs/22-sync-contract.md:112 ↔ docs/26-google-oauth.md:107.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/27-ui-performance.md
- Назначение: UI производительность и измерения (docs/27-ui-performance.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: AGENTS.md, docs/09-quality.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/design/18-design-system.md, docs/design/effects-audit.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/28-sync-provider-api.md
- Назначение: API sync провайдеров (docs/28-sync-provider-api.md:1).
- Устаревшее (строка → почему): 70 → C17: Шапка API тоже отменяет шифрование; пример v1 не помечен архивным.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/09-quality.md, docs/11-decisions.md, docs/14-sync.md, docs/21-sync-research.md, docs/22-sync-contract.md, docs/23-lan-sync-checks.md, docs/24-sync-runtime.md, docs/26-google-oauth.md.
- Противоречия (строка ↔ файл:строка): C17 docs/28-sync-provider-api.md:70 ↔ docs/22-sync-contract.md:93.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/29-recommendations.md
- Назначение: Рекомендации и алгоритм (docs/29-recommendations.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/02-research.md, docs/10-roadmap.md, docs/11-decisions.md, docs/22-sync-contract.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C14 docs/10-roadmap.md:50 ↔ docs/29-recommendations.md:3.
- Открытые вопросы внутри файла (строки): 3, 58, 172.

### docs/30-profiles.md
- Назначение: Профили и онбординг (docs/30-profiles.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/01-product.md, docs/15-phone-remote.md, docs/22-sync-contract.md, docs/checks/profiles/README.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C19 docs/checks/profiles/README.md:15 ↔ docs/30-profiles.md:68; C20 docs/22-sync-contract.md:118 ↔ docs/30-profiles.md:55; C25 docs/10-roadmap.md:43 ↔ docs/30-profiles.md:68.
- Открытые вопросы внутри файла (строки): 36, 39, 40, 49, 63.

### docs/31-embedded-search.md
- Назначение: Исследование автономного поиска (docs/31-embedded-search.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: README.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/32-search-plan.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): 167.

### docs/32-search-plan.md
- Назначение: Несколько поисковых серверов (docs/32-search-plan.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: README.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/31-embedded-search.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C07 docs/04-architecture.md:63 ↔ docs/32-search-plan.md:100; C13 docs/01-product.md:33 ↔ docs/32-search-plan.md:3; C15 docs/10-roadmap.md:62 ↔ docs/32-search-plan.md:3.
- Открытые вопросы внутри файла (строки): 60, 96, 168.

### docs/design/18-design-system.md
- Назначение: Визуальные правила и экраны (docs/design/18-design-system.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: AGENTS.md, CLAUDE.md, README.md, docs/01-product.md, docs/02-research.md, docs/04-architecture.md, docs/05-tv-ux.md, docs/06-torrents.md, docs/09-quality.md, docs/10-roadmap.md, docs/11-decisions.md, docs/12-agent-work.md, docs/13-home-design.md, docs/15-phone-remote.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/20-nuvio-carousel-reference.md, docs/22-sync-contract.md, docs/25-navigation.md, docs/27-ui-performance.md, docs/29-recommendations.md, docs/30-profiles.md, docs/31-embedded-search.md, docs/32-search-plan.md, docs/checks/profiles/README.md, docs/design/README.md, docs/design/brand/README.md, docs/design/effects-audit.md, docs/design/tokens/plasma-tokens.json.
- Противоречия (строка ↔ файл:строка): C22 docs/05-tv-ux.md:3 ↔ docs/design/18-design-system.md:3.
- Открытые вопросы внутри файла (строки): 235, 303, 396, 474.

### docs/design/README.md
- Назначение: Упаковка дизайн-пакета (docs/design/README.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/design/18-design-system.md, docs/design/brand/README.md, docs/design/tokens/plasma-tokens.json.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/design/effects-audit.md
- Назначение: Исторический аудит эффектов (docs/design/effects-audit.md:1).
- Устаревшее (строка → почему): 22 → C21: Гипотеза против позднейшего решения владельца.
- Дубли с: AGENTS.md, docs/09-quality.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/27-ui-performance.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C21 docs/design/effects-audit.md:22 ↔ docs/11-decisions.md:156.
- Открытые вопросы внутри файла (строки): 14, 34.

### docs/design/brand/README.md
- Назначение: Бренд-ассеты (docs/design/brand/README.md:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/design/18-design-system.md, docs/design/README.md, docs/design/tokens/plasma-tokens.json.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### docs/design/tokens/plasma-tokens.json
- Назначение: Верхний уровень токенов (docs/design/tokens/plasma-tokens.json:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/design/18-design-system.md, docs/design/README.md, docs/design/brand/README.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.
- Верхние ключи: name, version, color, type, spacing, radius, shadow. Значения не проверялись.

### docs/checks/profiles/README.md
- Назначение: Приёмка профилей (docs/checks/profiles/README.md:1).
- Устаревшее (строка → почему): 15 → C19: Исторический отчёт 25.11 не подтверждает текущий онбординг после 26.11.
- Дубли с: docs/01-product.md, docs/15-phone-remote.md, docs/22-sync-contract.md, docs/30-profiles.md, docs/design/18-design-system.md.
- Противоречия (строка ↔ файл:строка): C19 docs/checks/profiles/README.md:15 ↔ docs/30-profiles.md:68; C26 docs/10-roadmap.md:49 ↔ docs/checks/profiles/README.md:12.
- Открытые вопросы внутри файла (строки): явно не перечислены.

### settings.gradle.kts
- Назначение: Включённые Gradle модули (settings.gradle.kts:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: docs/03-stack.md, docs/04-architecture.md, docs/07-extensions.md.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.
- Include: :app-tv, :core:model, :core:network, :engine:torrserver, :data:torrent-search, :data:tmdb, :ui:design, :core:sync, :providers:sync:google-drive, :providers:sync:cursor-test.

### docs/design/design/screens/index.html
- Назначение: Указатель экранов (docs/design/design/screens/index.html:1).
- Устаревшее (строка → почему): явного текущего противоречия не установлено; исторические прогоны не текущие обещания.
- Дубли с: не найдены.
- Противоречия (строка ↔ файл:строка): не установлены; пропуски решений — в матрице.
- Открытые вопросы внутри файла (строки): явно не перечислены.
- Ссылки экранов в строке 7; полнота — раздел 10.

## 4. Матрица решений D1–D11

Отражено означает явное отражение хотя бы части составного решения, а не полноту. Нет означает отсутствие записи, а не дефект нерелевантного документа. Противоречит имеет приоритет; цитаты ≤20 слов. Датированный архивный вариант с явной отменой не считается действующим требованием.

D1 — storage sync/шифрование ядра/код LAN ещё есть; D2 — телефон R1/LAN/Solid/секреты/без кнопок навигации; D3 — профили R1/онбординг/PIN/буква+цвет; D4 — ряд/сортировка/без feedback/настройки; D5 — серверы/Авто/Источник/без шага; D6 — язык→sync→настройки; D7 — веб-эксперимент/отказ гибрида/native Tizen; D8 — QuickJS, runtime открыт; D9 — A02 отложена/без аппаратных обещаний; D10 — ветки/малые диффы; D11 — внешний TorrServer R1/AFR/Watch Next/skip/внешний плеер.

| Файл | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | D11 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| README.md | противоречит: «данные в Drive не шифруются (решение владельца 2026-11-23). OneDrive и Яндекс Диск идут после Google Drive.» (65) | отражено: README.md:45 | нет | отражено: README.md:5 | отражено: README.md:7 | нет | нет | нет | нет | нет | нет |
| AGENTS.md | отражено: AGENTS.md:24 | отражено: AGENTS.md:25 | нет | нет | нет | нет | нет | нет | нет | нет | отражено: AGENTS.md:20 |
| CLAUDE.md | отражено: CLAUDE.md:31 | отражено: CLAUDE.md:34 | отражено: CLAUDE.md:67 | нет | нет | нет | нет | нет | отражено: CLAUDE.md:67 | нет | отражено: CLAUDE.md:28 |
| docs/01-product.md | отражено: docs/01-product.md:26 | отражено: docs/01-product.md:27 | отражено: docs/01-product.md:35 | нет | отражено: docs/01-product.md:33 | нет | нет | нет | нет | нет | нет |
| docs/02-research.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | отражено: docs/02-research.md:109 |
| docs/03-stack.md | отражено: docs/03-stack.md:15 | отражено: docs/03-stack.md:20 | нет | нет | нет | нет | нет | нет | нет | нет | отражено: docs/03-stack.md:19 |
| docs/04-architecture.md | противоречит: «LAN требует одновременной доступности; Google Drive хранит ранее загруженные изменения до появления другого устройства. Собственный выделенный» (86) | противоречит: «последующая функция](15-phone-remote.md).» (86) | нет | нет | противоречит: «Каждый адаптер представлен своей вкладкой; загрузкой, повтором и кешем по вкладкам управляет приложение.» (63) | нет | нет | нет | нет | нет | нет |
| docs/05-tv-ux.md | нет | отражено: docs/05-tv-ux.md:62 | нет | нет | противоречит: «последнюю выбранную вкладку (на чистой установке JacRed). Поиск запускается при открытии вкладки кнопкой OK; простое перемещение» (15) | нет | нет | нет | нет | нет | отражено: docs/05-tv-ux.md:33 |
| docs/06-torrents.md | нет | нет | нет | нет | отражено: docs/06-torrents.md:5 | нет | нет | нет | отражено: docs/06-torrents.md:130 | нет | нет |
| docs/07-extensions.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/08-jellyfin.md | нет | нет | нет | нет | отражено: docs/08-jellyfin.md:7 | нет | нет | нет | нет | нет | нет |
| docs/09-quality.md | нет | нет | отражено: docs/09-quality.md:7 | нет | нет | нет | нет | нет | отражено: docs/09-quality.md:32 | нет | отражено: docs/09-quality.md:7 |
| docs/10-roadmap.md | отражено: docs/10-roadmap.md:3 | противоречит: «управление с телефона не блокируют R1.» (3) | отражено: docs/10-roadmap.md:15 | отражено: docs/10-roadmap.md:50 | противоречит: «движок, поиск раздач, предпочтения \| нет \| R1 \|» (43) | нет | нет | нет | нет | нет | отражено: docs/10-roadmap.md:3 |
| docs/11-decisions.md | противоречит: «синхронизация без кодов, связывания ТВ и шифрования.** Приоритет — простота подключения. Пользователь сканирует QR на ТВ» (13) | отражено: docs/11-decisions.md:12 | отражено: docs/11-decisions.md:10 | отражено: docs/11-decisions.md:174 | отражено: docs/11-decisions.md:9 | нет | нет | нет | отражено: docs/11-decisions.md:42 | нет | отражено: docs/11-decisions.md:14 |
| docs/12-agent-work.md | противоречит: «код удалён), несколько провайдеров одновременно, groupId, snapshots/journal, merge, settings scope; self-hosted — требования протокола \| A01,» (17) | противоречит: «пульт A15 — после R1. Изменения R1 в пользовательских данных сразу проектировать с переносимыми ID и» (32) | нет | нет | отражено: docs/12-agent-work.md:24 | нет | нет | нет | отражено: docs/12-agent-work.md:18 | нет | нет |
| docs/13-home-design.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/14-sync.md | противоречит: «Данные в Drive хранятся открытым JSON: история, позиции, отметки, избранное, выбор дорожек, общие настройки и адреса» (130) | нет | отражено: docs/14-sync.md:34 | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/15-phone-remote.md | нет | отражено: docs/15-phone-remote.md:12 | нет | отражено: docs/15-phone-remote.md:28 | нет | нет | нет | нет | нет | нет | нет |
| docs/16-reference-torrstream.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | противоречит: «в R1 не согласовано \|» (32) |
| docs/17-ui-checks.md | нет | нет | нет | нет | нет | нет | нет | нет | отражено: docs/17-ui-checks.md:123 | нет | отражено: docs/17-ui-checks.md:327 |
| docs/19-design-implementation.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/20-nuvio-carousel-reference.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/21-sync-research.md | отражено: docs/21-sync-research.md:3 | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/22-sync-contract.md | противоречит: «Шифрования данных нет (решение владельца 2026-11-23). `HistorySyncStore` записывает историю и журнал в одной транзакции Room. Приложение» (5) | нет | нет | отражено: docs/22-sync-contract.md:26 | отражено: docs/22-sync-contract.md:33 | нет | нет | нет | нет | нет | нет |
| docs/23-lan-sync-checks.md | противоречит: «Код, instrumentation и runner удалены 2026-11-23. Команды ниже зафиксированы для исторической ревизии.» (3) | нет | нет | нет | нет | нет | нет | нет | отражено: docs/23-lan-sync-checks.md:53 | нет | нет |
| docs/24-sync-runtime.md | отражено: docs/24-sync-runtime.md:19 | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/25-navigation.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/26-google-oauth.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/27-ui-performance.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/28-sync-provider-api.md | противоречит: «без шифрования, ключей группы, кодов восстановления и подтверждения нового ТВ; Drive перешёл на объекты v2. [Контракт» (3) | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/29-recommendations.md | нет | нет | нет | отражено: docs/29-recommendations.md:7 | нет | нет | нет | нет | отражено: docs/29-recommendations.md:3 | нет | нет |
| docs/30-profiles.md | нет | нет | отражено: docs/30-profiles.md:3 | отражено: docs/30-profiles.md:21 | нет | отражено: docs/30-profiles.md:68 | нет | нет | нет | нет | отражено: docs/30-profiles.md:29 |
| docs/31-embedded-search.md | нет | нет | нет | нет | отражено: docs/31-embedded-search.md:5 | нет | нет | нет | нет | нет | нет |
| docs/32-search-plan.md | нет | нет | нет | нет | отражено: docs/32-search-plan.md:1 | нет | нет | нет | нет | нет | нет |
| docs/design/18-design-system.md | отражено: docs/design/18-design-system.md:316 | отражено: docs/design/18-design-system.md:454 | нет | отражено: docs/design/18-design-system.md:495 | отражено: docs/design/18-design-system.md:327 | отражено: docs/design/18-design-system.md:422 | нет | нет | нет | нет | отражено: docs/design/18-design-system.md:710 |
| docs/design/README.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/design/effects-audit.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/design/brand/README.md | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/design/tokens/plasma-tokens.json | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/checks/profiles/README.md | нет | отражено: docs/checks/profiles/README.md:16 | отражено: docs/checks/profiles/README.md:1 | нет | нет | нет | нет | нет | отражено: docs/checks/profiles/README.md:16 | нет | отражено: docs/checks/profiles/README.md:12 |
| settings.gradle.kts | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |
| docs/design/design/screens/index.html | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет | нет |

Полнота: D1 список провайдеров/отмена LAN полнее 14:9, шифрование противоречит 14:130 и 22:5. D2 полнее 15:3–106 и 11:12, технические предложения не принимать автоматически. D3 полнее 30:5–12 и онбординг 30:66–70. D4 полнее 29:5–16; «история» vs избранное — раздел 11. D5 полнее 32:5–15,100 и DS:548. D6 «все настройки» ограничено DEVICE-секретами 22:30–44. D7 отсутствует целиком; запрет основной WebView-оболочки не фиксирует разрешённый эксперимент. D8 runtime открыт (07:23–25), QuickJS отсутствует. D9 отложена в 11:42; Google TV, 4K HDR (17:183) не A02 Google TV, 4K HDR. D10 отсутствует во всех входах. D11 полнее CLAUDE:67 и 05:33–56; 16:32 отстал.

## 5. Дубли по темам

| Тема | Файлы | Полнее/новее и расхождения |
| --- | --- | --- |
| Scope и релиз | README.md:1, AGENTS.md:1, CLAUDE.md:1, docs/01-product.md:1, docs/10-roadmap.md:1, docs/11-decisions.md:1, docs/12-agent-work.md:1 | Полнее 01+11; 12 новее (27.11). Расхождения C03/C04/C12–15. |
| Стек и модули | docs/03-stack.md:1, docs/04-architecture.md:1, docs/07-extensions.md:1, settings.gradle.kts:1 | Include — фактический список, целевые модули архитектуры не равны существующим. |
| Поиск раздач | README.md:1, docs/04-architecture.md:1, docs/05-tv-ux.md:1, docs/06-torrents.md:1, docs/31-embedded-search.md:1, docs/32-search-plan.md:1, docs/design/18-design-system.md:1 | Полнее/новее 32 (27.11); 31 — история исследования; 04/05 сохранили вкладки. |
| Синхронизация | docs/03-stack.md:1, docs/04-architecture.md:1, docs/09-quality.md:1, docs/11-decisions.md:1, docs/14-sync.md:1, docs/21-sync-research.md:1, docs/22-sync-contract.md:1, docs/23-lan-sync-checks.md:1, docs/24-sync-runtime.md:1, docs/26-google-oauth.md:1, docs/28-sync-provider-api.md:1 | Полнее 14/22/28, новее 22 (27.11); v1 и v2 смешаны в 28. |
| Главная и фокус | docs/05-tv-ux.md:1, docs/13-home-design.md:1, docs/19-design-implementation.md:1, docs/20-nuvio-carousel-reference.md:1, docs/25-navigation.md:1, docs/design/18-design-system.md:1 | Полнее DS+25, измерения 19/20. Ранний 13 не отражает принятые параметры. |
| Плеер | CLAUDE.md:1, docs/05-tv-ux.md:1, docs/06-torrents.md:1, docs/09-quality.md:1, docs/16-reference-torrstream.md:1, docs/17-ui-checks.md:1, docs/19-design-implementation.md:1 | Полнее проверки 17 (26.11); Google TV, 4K HDR и Google TV, 4K HDR — разные стенды. |
| Телефон | AGENTS.md:1, CLAUDE.md:1, docs/04-architecture.md:1, docs/10-roadmap.md:1, docs/12-agent-work.md:1, docs/15-phone-remote.md:1, docs/design/18-design-system.md:1 | Полнее 15+DS8.16; старые сроки в 04/10/12. |
| Рекомендации | docs/02-research.md:1, docs/10-roadmap.md:1, docs/11-decisions.md:1, docs/22-sync-contract.md:1, docs/29-recommendations.md:1, docs/design/18-design-system.md:1 | Полнее 29 (25.11); wire в 22; roadmap «нет» устарел. |
| Профили и онбординг | docs/01-product.md:1, docs/15-phone-remote.md:1, docs/22-sync-contract.md:1, docs/30-profiles.md:1, docs/checks/profiles/README.md:1, docs/design/18-design-system.md:1 | Полнее 30 (26.11), приёмка checks (25.11) проверяла шесть шагов. |
| UI производительность | AGENTS.md:1, docs/09-quality.md:1, docs/17-ui-checks.md:1, docs/19-design-implementation.md:1, docs/27-ui-performance.md:1, docs/design/18-design-system.md:1, docs/design/effects-audit.md:1 | Нормативно полнее 27+DS6.1; протоколы 17/19; гипотезы effects не решения. |
| Бренд и токены | docs/design/README.md:1, docs/design/brand/README.md:1, docs/design/tokens/plasma-tokens.json:1, docs/design/18-design-system.md:1 | Полнее brand+JSON; README описывает прежнюю упаковку. |
| Jellyfin | docs/01-product.md:1, docs/04-architecture.md:1, docs/08-jellyfin.md:1, docs/10-roadmap.md:1, docs/12-agent-work.md:1 | Полнее 08, после R1. Label LAN-sync в 08:17 устарел. |

## 6. Противоречия между файлами

Обе стороны цитируются; C02 относится к эталону задания, C19 — к исторической приёмке. Исправления и выбор вариантов не выполнены.

**C01. Шифрование D1.** «шифрование — в ядре \|» (docs/03-stack.md:15) ↔ «Шифрования данных нет (решение владельца 2026-11-23). `HistorySyncStore` записывает историю и журнал в одной транзакции Room. Приложение» (docs/22-sync-contract.md:5). Эталон поддержан стеком; запись владельца 23.11 отменяет его. Не выбирать версию.

**C02. LAN удалён / в эталоне ещё есть.** «её код не развивать. Не заменять синхронизацию одним экспортом БД; локальные записи работают при недоступных провайдерах.» (AGENTS.md:24) ↔ «Код, instrumentation и runner удалены 2026-11-23. Команды ниже зафиксированы для исторической ревизии.» (docs/23-lan-sync-checks.md:3). Первая цитата запрещает развитие, но не утверждает наличие: расхождение именно с эталоном D1.

**C03. Пульт не блокирует R1.** «управление с телефона не блокируют R1.» (docs/10-roadmap.md:3) ↔ «R1. В коде не реализовано. Пункты с пометкой *предложение* выбраны агентом и ждут подтверждения.» (docs/15-phone-remote.md:3). Релизный барьер не учитывает обязательный телефон.

**C04. A15 после R1.** «пульт A15 — после R1. Изменения R1 в пользовательских данных сразу проектировать с переносимыми ID и» (docs/12-agent-work.md:32) ↔ «входит в R1, только локальная сеть (решение 2026-11-25). Tizen/webOS — возможные будущие адаптации.» (CLAUDE.md:34). Порядок работы не обновлён.

**C05. Телефон как последующая функция.** «последующая функция](15-phone-remote.md).» (docs/04-architecture.md:86) ↔ «R1. В коде не реализовано. Пункты с пометкой *предложение* выбраны агентом и ждут подтверждения.» (docs/15-phone-remote.md:3). Срок в архитектуре устарел.

**C06. Вкладки поиска.** «последнюю выбранную вкладку (на чистой установке JacRed). Поиск запускается при открытии вкладки кнопкой OK; простое перемещение» (docs/05-tv-ux.md:15) ↔ «вкладок провайдеров нет. Без сети опрашивается только свой сервер в домашней сети. При обновлении ранее заданные» (docs/06-torrents.md:5). Нормативный сценарий отстал от решения 26.11.

**C07. Вкладки в контракте.** «Каждый адаптер представлен своей вкладкой; загрузкой, повтором и кешем по вкладкам управляет приложение.» (docs/04-architecture.md:63) ↔ «чип „Источник“ + панель»; шаг онбординга «Поиск раздач» убран.» (docs/32-search-plan.md:100). Адаптер не равен вкладке UI.

**C08. Выбор конфликтующей позиции.** «неразрешённый конфликт продолжения просмотра предлагает выбор. Подробности — [спецификация](14-sync.md).» (docs/05-tv-ux.md:64) ↔ «Выбор из двух конкурентных позиций в UI не требуется.» (docs/14-sync.md:77). Не смешивать merge с первоначальной заменой набора.

**C09. Обязательный LAN в отчёте.** «остаётся обязательной отдельной работой R1. В настройках нет работающего переключателя, который обещал бы обратное.» (docs/19-design-implementation.md:27) ↔ «LAN-синхронизации нет** (решение владельца 2026-11-21: слишком много нюансов); Google Nearby исключён. Код LAN-провайдера удалён, [отчёт эксперимента](23-lan-sync-checks.md)» (docs/14-sync.md:9). Исторический отчёт содержит действующее на вид указание.

**C10. LAN в зависимостях.** «LAN/pairing и Google-адаптера; проходит до R1.6, не после релиза. Порядок RE/R2/R3/R4/R5 можно поменять по приоритету владельца.» (docs/10-roadmap.md:24) ↔ «LAN-синхронизация исключена** — у неё слишком много нюансов и тонкостей. Синхронизация идёт только через провайдеров-хранилища: Google» (docs/11-decisions.md:17). Удалённая технология осталась зависимостью R1.S.

**C11. Watch Next ещё кандидат.** «в R1 не согласовано \|» (docs/16-reference-torrstream.md:32) ↔ «Watch Next и «Пропустить заставку» входят в R1, passthrough — после R1 (2026-11-24). Профили входят в» (CLAUDE.md:67). Не помечено как принятое после 24.11; противоречит D11.

**C12. TMDB ключ не реализован.** «пока не реализовано). Из результатов можно открыть раздачу в TorrServer, выбрать реальный видеофайл и подготовить поток.» (README.md:5) ↔ «Реализовано 2026-11-17. Ключ приложения: переменная окружения `PLASMA_TMDB_API_KEY` или `plasma.tmdbApiKey` в `local.properties` (не в Git) → `BuildConfig.TMDB_APP_KEY`.» (docs/04-architecture.md:134). Шапка README отстала от реализации и собственной инструкции сборки.

**C13. Поиск не реализован.** «ещё не реализовано), выбор раздачи и серии, встроенный плеер, просмотр через внешний TorrServer. Встроенный torrent engine» (docs/01-product.md:33) ↔ «Статус A18: реализованы модель, встроенный список, хранение, миграция, проверка соединения и координатор. Экран раздач, «Смотреть» и» (docs/32-search-plan.md:3). Устаревший статус A18/A19.

**C14. Рекомендаций нет.** «\| Рекомендации \| [29](29-recommendations.md), 8.19: ряд «Рекомендуем вам», сортировка «Для вас», следующая/новая серия в «Продолжить просмотр»,» (docs/10-roadmap.md:50) ↔ «Реализовано 2026-11-24 ([раздел «Реализация»](#реализация-2026-11-24)); замеры на Google TV, 4K HDR не выполнены. Пункты с пометкой *предложение* выбраны агентом» (docs/29-recommendations.md:3). Не разделены реализация и оставшаяся аппаратная приёмка.

**C15. Кода поиска нет.** «исследование и план 2026-11-26, кода нет \| R1 (решение 2026-11-26) \|» (docs/10-roadmap.md:62) ↔ «Статус A19: реализованы настройки серверов, выбор источника и состояния поиска. Список источников в плеере заменяет тело» (docs/32-search-plan.md:3). Сверка roadmap устарела.

**C16. Сборки нет.** «сейчас сборки и тестируемого приложения нет.» (docs/09-quality.md:42) ↔ «./gradlew :app-tv:assembleDebug # debug APK: app-tv/build/outputs/apk/debug/» (README.md:16). Bootstrap и build-система уже существуют.

**C17. Старый зашифрованный API v1.** «Ключ группы и существующий зашифрованный материал восстановления используются повторно.» (docs/28-sync-provider-api.md:70) ↔ «Зашифрованные объекты v1 прежних сборок игнорируются и не декодируются; их удаление не реализовано.» (docs/22-sync-contract.md:93). Шапка API тоже отменяет шифрование; пример v1 не помечен архивным.

**C18. Пять политик открыты.** «Пять предложений, перечисленных владельцем в задании, остаются открытыми политиками, не принятыми решениями. Технический контракт их не» (docs/14-sync.md:181) ↔ «Пять открытых политик из задания закрыты решениями 2026-11-21…23 и docs/14-sync.md.» (docs/11-decisions.md:130). Перечислить актуальные политики, убрать ссылку на неизвестное задание.

**C19. Шесть / пять шагов.** «Шесть шагов на чистой установке пройдены с пульта. Восстановление из снимка ядра проверено с локальным тестовым» (docs/checks/profiles/README.md:15) ↔ «Шагов 5 (шаг поиска раздач убран 2026-11-26). Предпочтения сохраняются в первый созданный профиль; добавленные в онбординге» (docs/30-profiles.md:68). Исторический отчёт 25.11 не подтверждает текущий онбординг после 26.11.

**C20. Room v4 / v7.** «Room schema остаётся v4: новый сериализованный aggregate хранится в существующей local_meta. Миграция materialized истории использует сохранённые» (docs/22-sync-contract.md:118) ↔ «миграцию 6 → 7 в одной транзакции вместе с последним профилем. Старые записи DataStore переносятся в» (docs/30-profiles.md:55). Версия в контракте не датирована как историческая.

**C21. Мгновенная смена backdrop.** «Если GPU > 10 мс — мгновенная смена \| гипотеза \|» (docs/design/effects-audit.md:22) ↔ «а не для отказа от перехода.» (docs/11-decisions.md:156). Гипотеза против позднейшего решения владельца.

**C22. Визуальная спецификация ещё не принята.** «Точные размеры и анимации ещё не утверждены.» (docs/05-tv-ux.md:3) ↔ «Визуальная спецификация принята к реализации запросом владельца 2026-11-17; последующие уточнения механики карусели имеют приоритет; до замены» (docs/design/18-design-system.md:3). Шапка UX не обновлена.

**C23. TorrStream не заимствован.** «код пока не заимствован. Последнее решение владельца разрешает GPLv3 ради надёжного playback и отменяет noncommercial-ограничение; проверка» (CLAUDE.md:42) ↔ «адаптированы из TorrStream Android [v1.1.41](https://github.com/cash94/TorrStream-Android/tree/b7019a9a131de842bb8df1c43075f07f075e29c1) (GPL-3.0, LICENSE этого commit рядом). AVI основан на Media3 1.11.1 (Apache-2.0,» (docs/16-reference-torrstream.md:50). Текущая инструкция устарела; ранние датированные отчёты сохраняются историей.

**C24. ADR002 предложен.** «\| 002 \| Предложено \| Kotlin + Compose for TV + Media3 \|» (docs/03-stack.md:66) ↔ «Bootstrap A01 выполнен: Gradle wrapper, version catalog, модуль `app-tv`; команды сборки перечислены в README.md. Перед работой» (CLAUDE.md:21). Реализация не заменяет основание принятия ADR; восстановить основание, не назначать автоматически.

**C25. Онбординг отсутствует в roadmap.** «\| Первый запуск \| 8.13: язык, синхронизация, «Восстановлено», движок, поиск раздач, предпочтения \| нет \| R1» (docs/10-roadmap.md:43) ↔ «Шагов 5 (шаг поиска раздач убран 2026-11-26). Предпочтения сохраняются в первый созданный профиль; добавленные в онбординге» (docs/30-profiles.md:68). Статус «нет» и шаг поиска отстали от реализации и пятишаговой спецификации.

**C26. Watch Next отсутствует в roadmap.** «\| Watch Next \| раздел 14 (`androidx.tvprovider`) \| нет \| R1 (решение 2026-11-24) \|» (docs/10-roadmap.md:49) ↔ «Watch Next` опубликовал запись A и удалил её после смены на B. Длительный тест утечек на» (docs/checks/profiles/README.md:12). Есть частичная реализация и проверка смены профиля; полная аппаратная приёмка не доказана.

**C27. Все проверки только эмулятор.** «проверено только в эмуляторе: каталог, поиск, карточка, избранное, история и «Продолжить», плеер с дорожками и «следующей» (docs/10-roadmap.md:66) ↔ «## Физический ТВ Google TV, 4K HDR — 2026-11-22 (ветка `design/mockups-2026-11-22`)» (docs/17-ui-checks.md:183). Общее утверждение roadmap отстало от физических проверок, но они не закрывают Google TV, 4K HDR A02.

**C28. OAuth client ещё отсутствует.** «нет OAuth client ID/client secret типа TV/Limited Input для проекта Plasma TV, включённого Drive API/consent configuration» (docs/22-sync-contract.md:112) ↔ «С зарегистрированным TV OAuth client Google вернул HTTP 400 `invalid_scope` для `https://www.googleapis.com/auth/drive.appdata` и его алиаса `drive.appfolder`.» (docs/26-google-oauth.md:107). Клиент уже зарегистрирован для live negative/positive challenge; пользовательский grant по-прежнему не подтверждён.

## 7. Устаревшие статусы

Различные числа тестов в датированных прогонах сами по себе не конфликтуют. Компиляция/наличие класса не доказывает поведение.
- C03: docs/10-roadmap.md:3 → docs/15-phone-remote.md:3.
- C04: docs/12-agent-work.md:32 → CLAUDE.md:34.
- C05: docs/04-architecture.md:86 → docs/15-phone-remote.md:3.
- C09: docs/19-design-implementation.md:27 → docs/14-sync.md:9.
- C11: docs/16-reference-torrstream.md:32 → CLAUDE.md:67.
- C12: README.md:5 → docs/04-architecture.md:134.
- C13: docs/01-product.md:33 → docs/32-search-plan.md:3.
- C14: docs/10-roadmap.md:50 → docs/29-recommendations.md:3.
- C15: docs/10-roadmap.md:62 → docs/32-search-plan.md:3.
- C16: docs/09-quality.md:42 → README.md:16.
- C18: docs/14-sync.md:181 → docs/11-decisions.md:130.
- C19: docs/checks/profiles/README.md:15 → docs/30-profiles.md:68.
- C20: docs/22-sync-contract.md:118 → docs/30-profiles.md:55.
- C22: docs/05-tv-ux.md:3 → docs/design/18-design-system.md:3.
- C23: CLAUDE.md:42 → docs/16-reference-torrstream.md:50.
- C24: docs/03-stack.md:66 → CLAUDE.md:21.
- C25: docs/10-roadmap.md:43 → docs/30-profiles.md:68.
- C26: docs/10-roadmap.md:49 → docs/checks/profiles/README.md:12.
- C27: docs/10-roadmap.md:66 → docs/17-ui-checks.md:183.
- C28: docs/22-sync-contract.md:112 → docs/26-google-oauth.md:107.
- Watch Next: 10-roadmap.md:49 «нет» против checks/profiles/README.md:12; найден app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextPublisher.kt:25. Полная аппаратная приёмка не доказана.
- TMDB: README.md:5, 01-product.md:41, 02-research.md:69, 12-agent-work.md:49 отстали от 04-architecture.md:134. Найдены app-tv/src/main/kotlin/app/plasmatv/tv/data/TmdbCredential.kt:11 и di/AppContainer.kt:114.
- Sync «контракт ещё не реализован» (04-architecture.md:69) против API 28:3. Найдены providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDriveProvider.kt:6 и core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt:15.
- Рекомендации: найдены core/model/src/main/kotlin/app/plasmatv/core/model/recommendations/Recommendations.kt:57,81 и app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt:78; поиск — data/torrent-search/src/test/kotlin/app/plasmatv/data/torrentsearch/SearchCoordinatorTest.kt:27. Это наличие, не прогон приёмки.
- Профили: app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/ProfileRepository.kt:109 и ui/profile/ProfileOnboarding.kt:44 найдены; 30:83 ссылается на датированную приёмку.
- Поиск имён LanIdentity/LanSyncProvider в Kotlin не дал результатов; include LAN отсутствует в settings.gradle.kts:24–36. Это ограниченная проверка, не полный аудит legacy-кода.
- Дат документов позже 2026-11-29: не обнаружено.

## 8. Битые ссылки

Проверены ](...) во всех 48 .md вне node_modules/build/.git; якорь удалён для проверки файла. Сетевые URL и anchor ID не проверялись.

| Где | Не существует | Предполагаемый путь / действие |
| --- | --- | --- |
| docs/17-ui-checks.md:26 | screenshots/home.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:26 | screenshots/media-details.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:26 | screenshots/season-episodes.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:40 | screenshots/torrent-files.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:40 | screenshots/stream-ready.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:48 | screenshots/playback-sintel.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:52 | screenshots/playback-error.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:189 | screenshots/target-tv-2026-11-22/ | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:213 | screenshots/target-tv-2026-11-22/history-menu-no-episode.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:214 | screenshots/target-tv-2026-11-22/error-torrserver-button-wrap.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:215 | screenshots/target-tv-2026-11-22/player-osd-dolby-vision-1440p-label.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:218 | screenshots/target-tv-2026-11-22/details-movie-continue-focus.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/17-ui-checks.md:219 | screenshots/target-tv-2026-11-22/sources-after-prepare-cancel.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/home.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/home-menu-open.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/details-movie.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/details-series.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/details-series-episodes.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/catalog.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/search.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/search-query.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/favorites.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/settings.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/releases.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:41 | screenshots/design/episode-sources.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:98 | screenshots/design/player.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:98 | screenshots/design/player-tracks.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:98 | screenshots/design/player-next.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:98 | screenshots/design/player-preparing.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:98 | screenshots/design/player-error.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:132 | screenshots/design/settings.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:132 | screenshots/design/state-error.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/19-design-implementation.md:132 | screenshots/design/search-keyboard.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/20-nuvio-carousel-reference.md:53 | screenshots/design/home-native-end-narrow.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/20-nuvio-carousel-reference.md:53 | screenshots/design/home-native-end-expanded.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/20-nuvio-carousel-reference.md:53 | screenshots/design/home-native-return.png | скриншот/архив не найден; восстановить артефакт либо убрать обещание ссылки |
| docs/22-sync-contract.md:114 | design/docs/design/screens/settings-sync.html | design/design/screens/settings-sync.html |
| docs/22-sync-contract.md:114 | design/docs/design/screens/settings-sync-add.html | design/design/screens/settings-sync-add.html |
| docs/22-sync-contract.md:114 | design/docs/design/screens/settings-sync-signin.html | design/design/screens/settings-sync-signin.html |
| docs/design/18-design-system.md:3 | 05-tv-ux.md | ../05-tv-ux.md |
| docs/design/18-design-system.md:3 | 13-home-design.md | ../13-home-design.md |

Пути без Markdown-ссылок (не включены в число): docs/design/README.md:5 docs/18-design-system.md → docs/design/18-design-system.md; :6 docs/design/screens/ → docs/design/design/screens/; :7 docs/brand/ → docs/design/brand/. Прежние пути также в DS:3 и index.html:7. HTML assets по условиям задачи не проверялись.

## 9. ID задач (таблица ID | где определён | где упомянут | расхождения)

Собраны Axx, R-этапы/RE/R-S, Pxx и ADR001…005. Pxx — требования, ADR — решения, не исполнимые задачи. Упоминания — все строки; интервалы Axx–Ayy сохраняют смысл диапазона. API28, кодеки, версии и номера разделов не задачи.

| ID | где определён | где упомянут | расхождения |
| --- | --- | --- | --- |
| A01 | docs/12-agent-work.md:7 | README.md:5; CLAUDE.md:21; docs/03-stack.md:3,27; docs/10-roadmap.md:8; docs/12-agent-work.md:7,8,9,12,17; docs/19-design-implementation.md:9 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A02 | docs/12-agent-work.md:8 | README.md:60; docs/03-stack.md:42; docs/10-roadmap.md:8,12; docs/11-decisions.md:42,93; docs/12-agent-work.md:8,11,15,32,34; docs/16-reference-torrstream.md:25,27,28,29,38; docs/17-ui-checks.md:57,77 | Отложена 11:42, но остаётся зависимостью A05/A09. |
| A03 | docs/12-agent-work.md:9 | README.md:5; docs/04-architecture.md:102; docs/06-torrents.md:65; docs/10-roadmap.md:8; docs/12-agent-work.md:9,14,15,19,34 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A04 | docs/12-agent-work.md:10 | README.md:5; docs/06-torrents.md:23; docs/10-roadmap.md:8; docs/12-agent-work.md:10,11,24,34; docs/32-search-plan.md:151 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A05 | docs/12-agent-work.md:11 | docs/04-architecture.md:39; docs/12-agent-work.md:11,12,13,15,17,34 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A06 | docs/12-agent-work.md:12 | docs/12-agent-work.md:12,13,32,44; docs/13-home-design.md:86; docs/17-ui-checks.md:24; docs/design/18-design-system.md:650 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A07 | docs/12-agent-work.md:13 | README.md:5; docs/01-product.md:41; docs/02-research.md:69; docs/04-architecture.md:121,132; docs/11-decisions.md:121; docs/12-agent-work.md:13,14,16,18,32,44,49,52; docs/13-home-design.md:86; docs/16-reference-torrstream.md:34; docs/17-ui-checks.md:24,57,177 | Встроенный ключ и реализован, и «не реализован» (C12). |
| A08 | docs/12-agent-work.md:14 | docs/04-architecture.md:96; docs/06-torrents.md:102; docs/12-agent-work.md:9,14,15,32,44; docs/16-reference-torrstream.md:21; docs/17-ui-checks.md:22,28,36,40,57 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A09 | docs/12-agent-work.md:15 | README.md:5; docs/04-architecture.md:109,115; docs/11-decisions.md:91,103,107,111,181; docs/12-agent-work.md:15,16,17,18,19,32,34,44,52; docs/16-reference-torrstream.md:9,24,25,26,29,30,46; docs/17-ui-checks.md:43,57,77,80,123,125,144,154,293; docs/19-design-implementation.md:45 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A10 | docs/12-agent-work.md:16 | docs/12-agent-work.md:16,32; docs/16-reference-torrstream.md:32; docs/32-search-plan.md:155 | Барьер 12:16 не перечисляет A15/A17/A18/A19 и профили, хотя они R1. |
| A11 | docs/12-agent-work.md:21 | docs/12-agent-work.md:21 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A12 | docs/12-agent-work.md:22 | docs/12-agent-work.md:22 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A13 | docs/12-agent-work.md:23 | docs/12-agent-work.md:23; docs/31-embedded-search.md:5 | В 12 после R1, в 31:5 — выполненное исследование до R1; разделить research и implementation. |
| A14 | docs/12-agent-work.md:17 | docs/11-decisions.md:162; docs/12-agent-work.md:16,17,18,32,52,54,56,58; docs/14-sync.md:160; docs/17-ui-checks.md:57; docs/23-lan-sync-checks.md:5; docs/26-google-oauth.md:3 | Код есть, живая приёмка открыта, legacy LAN/шифрование смешаны с API. |
| A15 | docs/12-agent-work.md:20 | docs/12-agent-work.md:20,28,32; docs/32-search-plan.md:153,155 | 12:32 после R1, 15:3 в R1. |
| A16 | docs/12-agent-work.md:19 | AGENTS.md:20; docs/12-agent-work.md:19,34 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| A17 | docs/12-agent-work.md:18 | README.md:5; docs/12-agent-work.md:18 | 12:18 реализовано, 10:50 «нет». |
| A18 | docs/12-agent-work.md:24; docs/32-search-plan.md:151 | docs/10-roadmap.md:62; docs/12-agent-work.md:24,25; docs/32-search-plan.md:3,85,151,152,155,165 | 12/32 реализовано, 10:62 кода нет. |
| A19 | docs/12-agent-work.md:25; docs/32-search-plan.md:152 | docs/10-roadmap.md:62; docs/12-agent-work.md:25,28; docs/32-search-plan.md:3,152,153,155 | 12/32 реализовано, 10:62 кода нет. |
| A20 | docs/12-agent-work.md:26 | docs/12-agent-work.md:26,27; docs/32-search-plan.md:155 | Отложено 26.11; не новая реализация. |
| A21 | docs/12-agent-work.md:27 | docs/12-agent-work.md:27; docs/32-search-plan.md:155 | Отложено вместе с A20. |
| A22 | docs/12-agent-work.md:28; docs/32-search-plan.md:153 | docs/10-roadmap.md:62; docs/12-agent-work.md:28; docs/32-search-plan.md:153,155 | A15,A19 согласованы в 12 и 32. |
| A73 | отдельного определения нет | docs/19-design-implementation.md:218 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P01 | docs/01-product.md:13 | docs/01-product.md:13 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P02 | docs/01-product.md:14 | docs/01-product.md:14; docs/16-reference-torrstream.md:13 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P03 | docs/01-product.md:15 | docs/01-product.md:15 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P04 | docs/01-product.md:16 | docs/01-product.md:16 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P05 | docs/01-product.md:17 | docs/01-product.md:17 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P06 | docs/01-product.md:18 | docs/01-product.md:18 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P07 | docs/01-product.md:19 | docs/01-product.md:19; docs/design/18-design-system.md:287 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P08 | docs/01-product.md:20 | docs/01-product.md:20 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P09 | docs/01-product.md:21 | docs/01-product.md:21 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P10 | docs/01-product.md:22 | docs/01-product.md:22 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P11 | docs/01-product.md:23 | docs/01-product.md:23 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P12 | docs/01-product.md:24 | docs/01-product.md:24 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P13 | docs/01-product.md:25 | docs/01-product.md:25 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P14 | docs/01-product.md:29 | docs/01-product.md:29 | В 01 таблице после P17; сохранить ID. |
| P15 | docs/01-product.md:26 | docs/01-product.md:26 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P16 | docs/01-product.md:27 | docs/01-product.md:27 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| P17 | docs/01-product.md:28 | docs/01-product.md:28 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R-S | отдельного определения нет | docs/10-roadmap.md:64 | В 10:64 R-S, определено R1.S (10:14). |
| R0 | docs/10-roadmap.md:7 | docs/10-roadmap.md:7 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1 | отдельного определения нет | README.md:45,57; AGENTS.md:17,20,24,25; CLAUDE.md:28,34,38,67; docs/01-product.md:26,27,28,33,35; docs/03-stack.md:15,19,20,67; docs/04-architecture.md:26,27,31,39,69,70,86,139; docs/05-tv-ux.md:7,62,64; docs/06-torrents.md:15,90,92; docs/07-extensions.md:3,9; docs/08-jellyfin.md:3; docs/09-quality.md:7,36; docs/10-roadmap.md:3,16,24,26,40,41,42,43,44,45,46,49,50,51,52,53,55,56,58,59,60,61,62; docs/11-decisions.md:10,12,14,17,18,24,30,36,43,45,54,55,59,63,74,75,82,125,174,189; docs/12-agent-work.md:16,17,19,21,22,23,32,34,52; docs/13-home-design.md:48,65; docs/14-sync.md:9,34; docs/15-phone-remote.md:3; docs/16-reference-torrstream.md:32; docs/19-design-implementation.md:27,49,128; docs/21-sync-research.md:7,9,95,96; docs/29-recommendations.md:3; docs/30-profiles.md:3,8,62; docs/31-embedded-search.md:180,243,244; docs/32-search-plan.md:155; docs/design/18-design-system.md:187,284,319; docs/checks/profiles/README.md:1 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.1 | docs/10-roadmap.md:8 | docs/10-roadmap.md:8 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.2 | docs/10-roadmap.md:9 | docs/10-roadmap.md:9,24 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.3a | docs/10-roadmap.md:10 | docs/10-roadmap.md:10,24 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.3b | docs/10-roadmap.md:13 | docs/10-roadmap.md:13,24 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.4 | docs/10-roadmap.md:11 | docs/10-roadmap.md:11,24 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.5 | docs/10-roadmap.md:12 | docs/10-roadmap.md:8,12,16,24 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.6 | docs/10-roadmap.md:15 | docs/10-roadmap.md:15,24,47,57 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R1.S | docs/10-roadmap.md:14 | docs/10-roadmap.md:14,24 | Старая зависимость LAN/pairing (10:24). |
| R2 | docs/10-roadmap.md:17 | docs/10-roadmap.md:17,24,61 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R3 | docs/10-roadmap.md:18 | docs/10-roadmap.md:18,24,60 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R4 | docs/10-roadmap.md:19 | docs/10-roadmap.md:19,24,63; docs/31-embedded-search.md:180 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| R5 | отдельного определения нет | docs/10-roadmap.md:24 | Упоминание в 10:24, определения нет. |
| R8 | отдельного определения нет | README.md:22,25; docs/09-quality.md:42; docs/17-ui-checks.md:88,119,295,307; docs/19-design-implementation.md:76,78,138,164,232; docs/27-ui-performance.md:25,83 | явных расхождений названия/зависимостей не установлено; датированный статус не текущая полнота |
| RE | docs/10-roadmap.md:16 | docs/03-stack.md:19; docs/06-torrents.md:15; docs/10-roadmap.md:16,24,58 | После R1; A16, не блокирует R1. |
| ADR 001 | docs/03-stack.md:65 | docs/03-stack.md:65 | Нет отдельной карточки контекст/последствия/основание. |
| ADR 002 | docs/03-stack.md:66 | docs/03-stack.md:66 | 002 всё ещё предложен (C24). |
| ADR 003 | docs/03-stack.md:67 | docs/03-stack.md:67 | Нет отдельной карточки контекст/последствия/основание. |
| ADR 004 | docs/03-stack.md:68 | docs/03-stack.md:68 | Нет отдельной карточки контекст/последствия/основание. |
| ADR 005 | docs/03-stack.md:69 | docs/03-stack.md:69 | Нет отдельной карточки контекст/последствия/основание. |

## 10. Макеты (число, неупомянутые)

106 экранных HTML + index (7 строк), отклонение от 21: +85. В index:7 ссылок 106, уникальных 106. Несуществующие: нет.
Вне индекса: нет.

Полный список имён; содержимое экранных HTML не читалось:

brand.html, catalog.html, details-desc-focus.html, details-desc-sheet.html, details-mark-watched.html, details-movie.html, details-series.html, details-watched-toast.html, details-watched.html, dialog-catalog-filters.html, dialog-clear-history.html, dialog-history-menu.html, dialog-reset-reco.html, dialog-resume.html, ext-consent.html, ext-install.html, favorites.html, file-select-extras.html, file-select-map.html, file-select-tabs.html, file-select-unknown.html, file-select.html, history.html, home-menu-open.html, home.html, onb-1-language.html, onb-2-sync.html, onb-2b-restored.html, onb-2c-who.html, onb-3-profile.html, onb-4-torrent.html, onb-5-prefs.html, phone-details.html, phone-episodes.html, phone-mine.html, phone-now.html, phone-pair.html, phone-profile.html, phone-releases.html, phone-search-add.html, phone-search-servers.html, phone-search.html, phone-settings-torrserver.html, phone-settings.html, phone-source.html, player-buffering.html, player-episodes.html, player-error.html, player-next.html, player-preparing.html, player-releases-switching.html, player-releases.html, player-switching.html, player-tracks.html, player.html, profile-delete.html, profile-edit.html, profile-manage.html, profile-pick.html, profile-pin.html, profile-rail.html, reco-catalog-sort-cold.html, reco-catalog-sort.html, reco-catalog.html, reco-home-continue.html, reco-home-row.html, releases-empty.html, releases-fallback.html, releases-offline.html, releases-pinned-down.html, releases-source.html, releases-switching.html, releases.html, remote-connected.html, screensaver.html, search-phone.html, search-results.html, search-typing.html, search.html, settings-about.html, settings-autopick.html, settings-extensions.html, settings-interface.html, settings-player.html, settings-profiles.html, settings-reco.html, settings-remote.html, settings-search-add.html, settings-search-own.html, settings-search-server.html, settings-search.html, settings-sync-add.html, settings-sync-server.html, settings-sync-signin.html, settings-sync.html, settings.html, state-history-empty.html, state-home-loading.html, state-home-offline.html, state-releases-error.html, state-search-empty.html, state-torrserver-error.html, update-available.html, update-downloading.html, watch-auto-fail.html, watch-auto.html.

Без точного имени/базового имени в .md (0): нет.

Без точного упоминания и без явного семейства вроде settings-search* (0): нет. Семейство не подтверждает отдельное описание состояния.


Последний коммит каждого макета (git log, содержимое не читалось):

| Имя | Последний коммит |
| --- | --- |
| brand.html | c551264 2026-11-24 обновлены доки дизайна |
| catalog.html | c551264 2026-11-24 обновлены доки дизайна |
| details-desc-focus.html | 70fe3b6 2026-11-25 Карточка: кнопка «Отметить просмотренным» рядом с «В избранное» |
| details-desc-sheet.html | 70fe3b6 2026-11-25 Карточка: кнопка «Отметить просмотренным» рядом с «В избранное» |
| details-mark-watched.html | 70fe3b6 2026-11-25 Карточка: кнопка «Отметить просмотренным» рядом с «В избранное» |
| details-movie.html | 70fe3b6 2026-11-25 Карточка: кнопка «Отметить просмотренным» рядом с «В избранное» |
| details-series.html | 70fe3b6 2026-11-25 Карточка: кнопка «Отметить просмотренным» рядом с «В избранное» |
| details-watched-toast.html | 98cf967 2026-11-25 Карточка: состояние «Просмотрено» и toast с отменой |
| details-watched.html | 98cf967 2026-11-25 Карточка: состояние «Просмотрено» и toast с отменой |
| dialog-catalog-filters.html | c551264 2026-11-24 обновлены доки дизайна |
| dialog-clear-history.html | c551264 2026-11-24 обновлены доки дизайна |
| dialog-history-menu.html | c551264 2026-11-24 обновлены доки дизайна |
| dialog-reset-reco.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| dialog-resume.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| ext-consent.html | c551264 2026-11-24 обновлены доки дизайна |
| ext-install.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| favorites.html | c551264 2026-11-24 обновлены доки дизайна |
| file-select-extras.html | 858d306 2026-11-25 Серии в раздаче: счётчики вкладок в бейджах |
| file-select-map.html | 270356c 2026-11-25 Серии в раздаче: панель «Указать серию» |
| file-select-tabs.html | 858d306 2026-11-25 Серии в раздаче: счётчики вкладок в бейджах |
| file-select-unknown.html | 858d306 2026-11-25 Серии в раздаче: счётчики вкладок в бейджах |
| file-select.html | 858d306 2026-11-25 Серии в раздаче: счётчики вкладок в бейджах |
| history.html | c551264 2026-11-24 обновлены доки дизайна |
| home-menu-open.html | c551264 2026-11-24 обновлены доки дизайна |
| home.html | c551264 2026-11-24 обновлены доки дизайна |
| onb-1-language.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| onb-2-sync.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| onb-2b-restored.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| onb-2c-who.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| onb-3-profile.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| onb-4-torrent.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| onb-5-prefs.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| phone-details.html | 068d6f6 2026-11-25 Веб-приложение на телефоне: в R1, спецификация и макеты |
| phone-episodes.html | 068d6f6 2026-11-25 Веб-приложение на телефоне: в R1, спецификация и макеты |
| phone-mine.html | 447d33c 2026-11-25 Профили на телефоне: аватар в шапке, смена профиля ТВ |
| phone-now.html | 447d33c 2026-11-25 Профили на телефоне: аватар в шапке, смена профиля ТВ |
| phone-pair.html | 068d6f6 2026-11-25 Веб-приложение на телефоне: в R1, спецификация и макеты |
| phone-profile.html | 447d33c 2026-11-25 Профили на телефоне: аватар в шапке, смена профиля ТВ |
| phone-releases.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| phone-search-add.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| phone-search-servers.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| phone-search.html | 447d33c 2026-11-25 Профили на телефоне: аватар в шапке, смена профиля ТВ |
| phone-settings-torrserver.html | 068d6f6 2026-11-25 Веб-приложение на телефоне: в R1, спецификация и макеты |
| phone-settings.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| phone-source.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| player-buffering.html | c551264 2026-11-24 обновлены доки дизайна |
| player-episodes.html | f017f81 2026-11-25 Плеер: выбор серии и раздачи внутри, без закрытия плеера |
| player-error.html | c551264 2026-11-24 обновлены доки дизайна |
| player-next.html | c551264 2026-11-24 обновлены доки дизайна |
| player-preparing.html | c551264 2026-11-24 обновлены доки дизайна |
| player-releases-switching.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| player-releases.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| player-switching.html | f017f81 2026-11-25 Плеер: выбор серии и раздачи внутри, без закрытия плеера |
| player-tracks.html | c551264 2026-11-24 обновлены доки дизайна |
| player.html | c551264 2026-11-24 обновлены доки дизайна |
| profile-delete.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| profile-edit.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| profile-manage.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| profile-pick.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| profile-pin.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| profile-rail.html | e1a0f3b 2026-11-25 Профили: решение владельца, спецификация, макеты, онбординг |
| reco-catalog-sort-cold.html | 982e5eb 2026-11-24 Рекомендации: спецификация, решения владельца и макеты |
| reco-catalog-sort.html | 982e5eb 2026-11-24 Рекомендации: спецификация, решения владельца и макеты |
| reco-catalog.html | 982e5eb 2026-11-24 Рекомендации: спецификация, решения владельца и макеты |
| reco-home-continue.html | 982e5eb 2026-11-24 Рекомендации: спецификация, решения владельца и макеты |
| reco-home-row.html | 982e5eb 2026-11-24 Рекомендации: спецификация, решения владельца и макеты |
| releases-empty.html | 1975700 2026-11-26 Поиск раздач: свести план и дизайн в одни правила |
| releases-fallback.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| releases-offline.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| releases-pinned-down.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| releases-source.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| releases-switching.html | 1975700 2026-11-26 Поиск раздач: свести план и дизайн в одни правила |
| releases.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| remote-connected.html | 068d6f6 2026-11-25 Веб-приложение на телефоне: в R1, спецификация и макеты |
| screensaver.html | c551264 2026-11-24 обновлены доки дизайна |
| search-phone.html | 190eae3 2026-11-25 Поиск: системная клавиатура вместо своей, микрофон и телефон по краям, история |
| search-results.html | 190eae3 2026-11-25 Поиск: системная клавиатура вместо своей, микрофон и телефон по краям, история |
| search-typing.html | 190eae3 2026-11-25 Поиск: системная клавиатура вместо своей, микрофон и телефон по краям, история |
| search.html | 190eae3 2026-11-25 Поиск: системная клавиатура вместо своей, микрофон и телефон по краям, история |
| settings-about.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-autopick.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-extensions.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-interface.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-player.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-profiles.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-reco.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-remote.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-search-add.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-search-own.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-search-server.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-search.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-sync-add.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-sync-server.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-sync-signin.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings-sync.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| settings.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| state-history-empty.html | c551264 2026-11-24 обновлены доки дизайна |
| state-home-loading.html | c551264 2026-11-24 обновлены доки дизайна |
| state-home-offline.html | c551264 2026-11-24 обновлены доки дизайна |
| state-releases-error.html | 1975700 2026-11-26 Поиск раздач: свести план и дизайн в одни правила |
| state-search-empty.html | 190eae3 2026-11-25 Поиск: системная клавиатура вместо своей, микрофон и телефон по краям, история |
| state-torrserver-error.html | c551264 2026-11-24 обновлены доки дизайна |
| update-available.html | c551264 2026-11-24 обновлены доки дизайна |
| update-downloading.html | c551264 2026-11-24 обновлены доки дизайна |
| watch-auto-fail.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |
| watch-auto.html | cb5088b 2026-11-26 Источники поиска раздач: несколько серверов, «Авто», свой сервер |

## 11. Неясно
- Эталон D1 требует шифрования и оставленного LAN-кода; 11:13/17 сообщает об отмене/удалении. Коллизия источников задания не разрешает вернуть код или криптографию.
- D7 и QuickJS D8 отсутствуют; AGENTS.md:5 запрещает WebView как основу UI, но это не запрет разрешённого измерительного эксперимента.
- D4: 29:9–10 говорит «без истории нет», 29:36 допускает профиль после одного избранного. Возможно, история означает активность вообще; определить термин.
- D6: «все настройки» (DS:422) ограничено DEVICE-секретами (22:30–44) и backend/decoder (14:66). Не решать, буквальное это противоречие или сокращённая формулировка.
- Лимит 8, пауза PIN 30 с, алиас UUID и переключение профиля с телефона остаются предложениями (30:36–49,63), но часть уже реализована (checks/profiles:38). Реализация не превращает предложения в принятые решения.
- 28:70–85 одновременно описывает прежнюю совместимость Drive v1 и текущий v2; нужны явные версии и границы применимости. Очистка объектов и координация поколений открыты (22:96).
- A02 — Google TV, 4K HDR; Google TV, 4K HDR/Google TV, 4K HDR в 17:183 и 27:61,76 — иные стенды, не противоречие отсрочке Google TV, 4K HDR.
- Даты шапок 01:3, 11:3, DS:3 старше последних коммитов: неизвестно, дата основания или обновления.
- 08:7 о нескольких серверах/профилях относится к Jellyfin; не доказано противоречие профилям Plasma из 30:3.
- Ссылки-якоря, значения JSON, ресурсы HTML и все реализации Kotlin не проверялись. Полный машинный проход текста использован для ссылок/ID/дат; исторические тесты не повторялись.

## 12. Секреты (только путь:строка)

Подтверждённых буквальных секретов в разрешённых для чтения документах не выявлено. Placeholders, публичные SHA-256, имена переменных и частные IP не признаны секретами. Значения JSON и экранный HTML не исследовались; аудит секретов исходников не выполнялся.

## 13. План перестройки

Предложение, не принятое решение. Все изменения — ветками и малыми диффами, не полной заменой (D10 задания). У каждого нормативного файла шапка «Цель / Статус / Дата / Связанные / Открытые вопросы»; дата решения и последнего обновления отдельно. У отчёта дополнительно commit, стенд и граница применимости.

Целевая структура docs/:

- README.md — индекс нормативных документов, исследований и проверок; корневой README — вход и сборка.
- 01-product.md — Pxx и scope; 11-decisions.md — основания, даты, supersedes и раздел «Отменено».
- 03-stack.md — текущий стек/кандидаты; 04-architecture.md — границы и модели, без хроники реализации.
- 05-tv-ux.md — сценарии и внешний плеер; 06-torrents.md — движок/сессия/файлы; политика поиска только в 32-search-plan.md.
- 07-extensions.md, 08-jellyfin.md — будущие спецификации; не реализовывать нерешённый runtime.
- 09-quality.md — критерии приёмки; 10-roadmap.md — единственный реестр релизных барьеров; 12-agent-work.md — артефакты/зависимости без дублирующих статусов.
- 14-sync.md — продуктовые правила; 22-sync-contract.md — wire/реестр; 24-sync-runtime.md — планировщик; 26-google-oauth.md — конфигурация; 28-sync-provider-api.md — только текущий API.
- 15-phone-remote.md, 29-recommendations.md, 30-profiles.md, 32-search-plan.md — канонические функциональные спецификации.
- 25-navigation.md, 27-ui-performance.md — фокус и обязательная методика проверки.
- design/18-design-system.md — визуальные правила; design/README.md — реальные пути; design/brand/README.md — ассеты; design/tokens/plasma-tokens.json — токены.
- design/design/screens/index.html — полный индекс макетов; вложенность не менять до отдельной задачи.
- research/ — датированные 02,13,16,20,21,31 с указанием, какие выводы отменены.
- checks/ — датированные разделы 17/19 по стендам; сохранить checks/profiles; effects-audit как исторический отчёт.
- agents/audit.md — вход перестройки, не источник новых требований.

Группы параллельного переписывания без пересечения файлов (запуск агентов не выполнялся):

| Группа | Файлы | Что сделать |
| --- | --- | --- |
| G0 | docs/11-decisions.md | Сначала уточнить D1; внести D7/D8/D10 с основанием; «Отменено». |
| G1 | README.md, AGENTS.md, CLAUDE.md, docs/01-product.md, docs/10-roadmap.md, docs/12-agent-work.md | После G0 согласовать scope и барьеры R1, убрать копии статусов. |
| G2 | docs/03-stack.md, docs/04-architecture.md, docs/07-extensions.md, docs/08-jellyfin.md | Модули/include, текущие контракты и будущие кандидаты; QuickJS не назначать решением. |
| G3 | docs/14-sync.md, docs/22-sync-contract.md, docs/24-sync-runtime.md, docs/26-google-oauth.md, docs/28-sync-provider-api.md | Свести v1/v2 и защиту, bootstrap и политики; не менять код. |
| G4 | docs/05-tv-ux.md, docs/06-torrents.md, docs/15-phone-remote.md, docs/25-navigation.md, docs/29-recommendations.md, docs/30-profiles.md, docs/32-search-plan.md | Свести сценарии, онбординг, Источник и технические предложения. |
| G5 | docs/design/18-design-system.md, docs/design/README.md, docs/design/brand/README.md, docs/design/tokens/plasma-tokens.json | Пути, 106 макетов, ссылки на функциональные спецификации. Не менять HTML без задачи. |
| G6 | docs/02-research.md, docs/09-quality.md, docs/13-home-design.md, docs/16-reference-torrstream.md, docs/17-ui-checks.md, docs/19-design-implementation.md, docs/20-nuvio-carousel-reference.md, docs/21-sync-research.md, docs/23-lan-sync-checks.md, docs/27-ui-performance.md, docs/31-embedded-search.md, docs/design/effects-audit.md, docs/checks/profiles/README.md | Отделить правила от истории; восстановить ссылки и артефакты; сохранить измерения. |

Что переносить в «Отменено» 11-decisions.md (только с уже имеющимся основанием):

- LAN R1: 21-sync-research.md:7,9,93–95; 19-design-implementation.md:27; 10-roadmap.md:24. Отмена 11-decisions.md:17.
- Lamport/rank: 14-sync.md:161–171; замена timestamp/deviceId в 22-sync-contract.md:55–61. Сохранить исторические результаты.
- Групповой ключ/recovery/enrollment: 11-decisions.md:21 и старые примеры 28:70–85 — после уточнения D1, документированная отмена 11:13 уже есть.
- drive.appdata как рабочий TV scope: 11:145 и 21:67–73; живой invalid_scope в 26:107.
- Пульт после R1: 12:32, 04:86, 10:3; новое основание 11:12.
- Поисковые вкладки и шаг поиска онбординга: 05:15–23, 04:63; новое основание DS:548 и 32:100.
- Watch Next «не согласовано»: 16:32; основание 11:14.
- Мгновенный backdrop по GPU: effects-audit:22; основание 11:156.
- TorrentSearch/прямые трекеры, база на ТВ, Torrentio: 31:167–180,239–249; основание 11:194–210 и 32:15. Различать «отклонено» и «отложено».
- Гибрид TorrStream D7 — записи нет; добавить основание из задания владельца, не выдавать старый общий запрет WebView за это решение.

Что сливается/архивируется: исследования и отчёты G6 переносить с датами/commit и перенаправлениями ссылок; не удалять доказательства. Дубли статусов README/01/04/19 заменить ссылками на 10/12 и отчёты. Разные стенды 17/19 не сливать в единое «проверено на целевом ТВ». Сборку, Kotlin, макеты и ассеты не менять без отдельного объёма.

## 14. Кандидаты в вопросы владельцу
- Какой вариант D1 актуален? / шифрование ядра и LAN-код ещё есть либо решение 23.11: открытый JSON и LAN удалён / docs/03-stack.md:15, docs/11-decisions.md:13,17, docs/22-sync-contract.md:5, docs/23-lan-sync-checks.md:3. Ответ меняет весь sync-пакет.
- Что значит «есть история» в D4? / только просмотры либо совокупность активности с избранным / docs/29-recommendations.md:9–10,34. Меняет условия ряда и default сортировки.
- Обновлять серверы только APK или отдельным файлом? / только APK (текущий план) либо отдельный проверяемый список / docs/32-search-plan.md:168–170. Меняет механизм поставки.
- Какие поджанры нужны R1? / список тематических подборок по keywords либо уточнённая граница без отдельной таксономии / docs/10-roadmap.md:55, docs/11-decisions.md:121. Меняет остаток A07, не означает отмену требования.
- Какое условие завершит D7? / сравнительный отчёт либо отдельное последующее архитектурное решение / запись D7 отсутствует, AGENTS.md:5 запрещает основную WebView-оболочку. Зафиксировать эксперимент из задания, не начинать зависимую разработку.

Проверки аудита: инвентарь/карточки/матрица построены из одного списка, матрица заполняет D1–D11 для каждого входа. Проверены существование файлов ссылок, список экранов, git log, даты и ID; не повторялись Gradle/аппаратные/сетевые проверки, лицензии внешних commit, значения JSON, экранный HTML и реализации Kotlin.
