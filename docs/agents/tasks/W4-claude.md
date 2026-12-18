# W4 — задачи Claude (ночь 2026-11-30)

Исполнители: claude `claude-sonnet-5-5` (effort указан). Каждый — только свою группу. Владелец спит, оркестратор отвечает на вопросы; неописанное, влияющее на поведение → `orca orchestration ask`.
Общие условия: `AGENTS.md`, `docs/agents/tasks/W1-common.md` (эмулятор `-no-window`; ключ TMDB — копия `./local.properties`, не коммитить). Ветка от main; перед финальным коммитом `git merge main`. Отчёт — формат AGENTS.md.

## RV — ревью A46 и A25 (effort `medium`; авторы — Codex)
Ветки `contributor/w3-a46` (контракт `docs/agents/tasks/W3-codex.md` группа G-A46, ADR 006 п.8/Q4) и `contributor/w3-a25` (группа G-A25; ветки API: 31+ трёхаргументный `setFrameRate` seamless→always, 30 двухаргументный + fallback `preferredDisplayModeId`, 28–29 `preferredDisplayModeId`; восстановление режима). Отчёты авторов: `/tmp/a46-report.md`, `/tmp/a25-report.md`.
Проверить: пункты контракта; корректность (жизненный цикл окна/Surface, восстановление режима при выходе/фоне/смерти процесса, гонки при смене настройки прокси, пересоздание клиента TMDB и кеша); секреты/адрес прокси целиком не в логах; литералы вне Tokens; выход за границы (A46 разрешено `core/sync` whitelist `tmdb.proxyUrl`); тесты; конфликты двух веток между собой и с main (`git merge-tree`).
Результат: `docs/agents/reviews/W4-a46-a25.md` — итог по каждой ветке (мержить / после правок / нет), таблица находок. Код не править.

## FX — затемнение меню без Offscreen (effort `medium`; эмулятор порт 5578)
Входы: `docs/checks/bug-menu-scrim/README.md` (исследование), `docs/checks/bug-menu-scrim/owner-tv-photo.jpg`, `app-tv/.../ui/navigation/NavRail.kt:53–55` (градиент `Bg` 100→95→70→40% с `CompositingStrategy.Offscreen`), DS раздел NavRail/раскрытое меню и 7.1, макет `docs/design/design/screens/home-menu-open.html`.
Границы: `NavRail.kt` (и файл затемнения, если вынесен), при необходимости новый токен в `ui/design/.../Tokens.kt`. Ничего больше.
Сделать: рисовать затемнение напрямую (`drawBehind`/`Modifier.background(Brush)` без `graphicsLayer`/Offscreen), те же цвета и стопы, что в DS/макете; если DS задаёт иначе, чем код, — прав DS. Проверить, что вид на эмуляторе не изменился (скриншоты до/после «Поиск» и «Главная» с открытым меню, профиль яркости как в исследовании), производительность — `adb shell dumpsys gfxinfo app.plasmatv.tv.debug` до/после открытия меню (кадры не хуже).
Собрать debug APK для владельца: `./gradlew :app-tv:assembleDebug`, скопировать в `./build-artifacts/plasma-debug-scrim-fix.apk` (каталог создать; он должен быть в `.gitignore` — если нет, НЕ коммитить APK, указать в отчёте).
Результат: раздел «Исправление 2026-11-30» в `docs/checks/bug-menu-scrim/README.md` (скриншоты рядом), коммит. Проверки: `./gradlew :app-tv:testDebugUnitTest :app-tv:assembleDebug :app-tv:lintDebug`.

## DOC — решения и статусы (effort `low`)
Только `docs/11-decisions.md`, `docs/10-roadmap.md`, `docs/design/18-design-system.md`. Точечные правки (`docs/agents/doc-rules.md`).
1. 11-decisions, записи 2026-11-29: обновления APK — из GitHub Releases `plasma-media/plasma-android` (последний релиз, asset по ABI, fallback universal); карточка, открытая deep link-ом без экранов приложения ниже, по «Назад» выходит в лаунчер (Watch Next открывает карточку с продолжением); ширина диалога 440–460 dp по DS (макет не обязывает 460); 2026-11-30: текст «Серверы не найдены…» на шаге TorrServer онбординга оставить.
2. DS 8.13: строка о тексте «Серверы не найдены…» (взять точную строку из `app-tv/src/main/res/values/profile_strings.xml`).
3. 10-roadmap: статусы A34, A36, A37, A43, A44, A45 → `сделано` (в приёмке: «эмулятор tv34 2026-11-29/30; аппаратно → A02»; A34 — «принято с замечаниями, см. A47»); новые задачи (следующие свободные ID): «Онбординг: контраст недоступных карточек и 7 низких замечаний» (claude-ui, dep A34, ссылка `checks/a34-onboarding/README.md`); «Дедупликация UI входа/синхронизации в ui/profile» (claude-ui, dep A34, ссылка `agents/reviews/W2-a34-code.md` P3); «Затемнение меню: полосы на ТВ» (claude-ui, ссылка `checks/bug-menu-scrim/README.md`, приёмка — проверка владельцем на его ТВ). В A41 остаток: «перекрытие кнопки „К раздачам“ и подсказки на заставке подготовки». A46, A25 не трогать (ждут ревью).
4. `python3 docs/agents/check-links.py` по трём файлам → 0. Коммит.

## UI — онбординг: контраст и низкие замечания (effort `medium`; эмулятор порт 5580)
Входы: `docs/checks/a34-onboarding/README.md` раздел «Независимая приёмка 2026-11-30» (1 средняя: недоступные карточки темнее макета, контраст 2,16 против 5,44; 7 низких), макеты `onb-*.html`, DS 8.13.
Границы: `app-tv/.../ui/profile/**`, строки, новые токены в `Tokens.kt` (существующие не менять).
Сделать: среднее замечание обязательно; низкие — каждое, если правка ≤10 строк, иначе перечислить в отчёте. Повторная съёмка затронутых шагов RU/EN, раздел «Правки 2026-11-30» в README приёмки. Проверки: `./gradlew :app-tv:testDebugUnitTest :app-tv:assembleDebug :app-tv:lintDebug`; `git diff main...HEAD -- . ':!ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt' | grep -E '^\+.*([0-9]+\.dp|Color\(0x)'` → пусто.
