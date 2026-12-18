# W2-review-a43 — ревью A43-impl (автор — Codex)

Исполнитель: claude, `claude-sonnet-5-5`, effort `medium`. Причина: другое семейство моделей; проверка по ADR и контракту.

## Цель
Проверить ветку `contributor/w2-a43impl` (перенос TMDB в `:providers:catalog:tmdb`, `:core:catalog`) до мержа в main.

## Входы
ADR 006 — `docs/04-architecture.md` раздел «Провайдеры»; контракт `docs/agents/tasks/A43-impl.md`; `AGENTS.md`; дифф `git diff main...contributor/w2-a43impl`; отчёт автора `/tmp/a43-report.md` (если доступен).

## Границы
Только чтение. Создать `docs/agents/reviews/W2-a43.md`, коммит в свою ветку. Gradle — по желанию один прогон `./gradlew test` в своём worktree.

## Проверки
1. Соответствие ADR: что в ядре, что в провайдере; UI/ViewModel не импортируют `app.plasmatv.providers.catalog.tmdb` и бывший `app.plasmatv.data.tmdb` (`grep -rn` по `app-tv/src/main/kotlin/app/plasmatv/tv/ui`); регистрация в `AppContainer` по образцу sync; `:data:tmdb` удалён или помечен по ADR.
2. Поведение не изменилось: ID каталога, кеш, ключ TMDB (встроенный и личный), обработка ошибок/отмены, секреты не в логах.
3. Каждый пункт алгоритма и граничный случай контракта A43-impl: выполнен / нет (файл:строка).
4. Тесты: перенесены, новые проверяют capabilities и регистрацию.
5. Устаревшие пути в docs (автор упомянул 5 в `docs/04-architecture.md`) — перечислить строки.
6. `Color(0x…)`/`.dp` вне Tokens, новые зависимости, выход за границы.

## Формат
```
# Ревью A43-impl — claude-sonnet-5-5 — 2026-11-29
## Итог: мержить / после правок / нет
## Находки
| # | Серьёзность | Файл:строка | Проблема | Правка |
## Пункты контракта: статус
## Устаревшие пути в docs
```

## Стоп-условие
Неописанное → `orca orchestration ask`.
