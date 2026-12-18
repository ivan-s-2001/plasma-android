# P2-B-G5 — дизайн-система, бренд, качество, производительность UI

Исполнитель: codex, `gpt-6.1-sol`, effort `medium`. Причина: пути, индексы и статусы; содержание вёрстки НЕ меняется.
Общий контракт: `docs/agents/tasks/P2-B-common.md` (прочитать).

## Файлы
`docs/design/18-design-system.md`, `docs/design/README.md`, `docs/design/brand/README.md`, `docs/09-quality.md`, `docs/27-ui-performance.md`.

## Специфика
1. 18-design-system: только шапка R1, пути, ссылки, «Открытые вопросы». НЕ менять числа, токены, размеры, описания экранов. Добавить раздел `## Макеты` (или дополнить существующий): каталог `docs/design/design/screens/`, канонический список — `index.html`, фактическое число HTML-экранов (посчитать `ls docs/design/design/screens/*.html | grep -v index.html | wc -l`), правило «px/2 = dp, 1920×1080 px = 960×540 dp». Шаг онбординга «Поиск раздач» (если описан как действующий) → удалён 2026-11-26, в отчёт.
2. design/README.md: реальные пути (`design/screens`, `tokens/plasma-tokens.json`, `brand/`, `18-design-system.md`); команда скриншота макета — ссылка на раздел 9 18-design-system.
3. brand/README.md: шапка, пути к svg/png/android/store.
4. 09-quality: C16 «сборки нет» → устарело (README: `./gradlew :app-tv:assembleDebug`); удалить, в отчёт. Аппаратная приёмка Google TV, 4K HDR (A02) — открыта/отложена, физического ТВ нет; эмулятор не подтверждает HDR/DV/AFR.
5. 27-ui-performance: отделить методику (действует) от датированных замеров (пометка «(история, <дата>, <носитель>)»). Замеры на Google TV, 4K HDR/Google TV, 4K HDR не выдавать за приёмку Google TV, 4K HDR.
6. Плотные числа 18-design-system: не переформатировать таблицы.
