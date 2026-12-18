# Privacy reclean

Дата: 2026-12-16
Инструмент: `tools/check-privacy.py` (шаблоны `local/privacy-patterns.txt` — локальные, вне git; путь переопределяется аргументом `--patterns`).

## До и после

| Категория | Находок до | Файлов до | Находок после |
| --- | ---: | ---: | ---: |
| Локальные IP-адреса (ТВ/серверы владельца) | 48 | 24 | 0 |
| Модели ТВ (бренд, номер модели) | 22 | 15 | 0 |
| Часовой пояс (город, смещение) | 10 | 6 | 0 |
| Префикс веток с личным аккаунтом | 67 | 51 | 0 |
| Версия/имя личного сервера | 1 | 1 | 0 |
| **Итого** | **148** | **65** | **0** |

Файлы между категориями пересекаются (один файл мог содержать несколько категорий), поэтому сумма файлов по категориям больше общего числа уникальных файлов.

## Правки (точечные, смысл предложений сохранён)

- **Адреса:** только проза отчётов/ревью → `<адрес ТВ>`; тестов и примеров с этими адресами в дереве нет, правило «разные адреса остаются разными» не применялось.
- **Модели ТВ:** проза → «целевой ТВ» / «Google TV, 4K HDR» по контексту; английский комментарий в `DetailsProbe.kt` → «Target TV»; комментарий в `DolbyVisionBaseLayer.kt` (только комментарий, поведение не изменено) → «целевой ТВ». Публичные упоминания брендов в исследованиях (отчёты TorrStream, сообщения сообщества о других моделях) нейтрализованы до «ТВ» — это не данные владельца, но шаблон их ловит.
- **Часовой пояс:** убран, даты и время остались без пояса.
- **Префикс веток:** `аккаунт/имя-ветки` → `имя-ветки` во всех отчётах/ревью/дорожной карте.
- **Личный сервер:** версия в фикстуре `SettingsMenuStatusTest.kt` заменена нейтрально; тест проверяет уровень статуса, не строку версии.

## Проверки

- `python3 tools/check-privacy.py` → `privacy: 0 hits`, exit 0.
- Ручная проверка скрипта на временном дереве с шаблоном-заглушкой: находка → `путь:строка: pattern #1`, exit 1; отсутствующий файл шаблонов → `privacy: no local patterns, skipped`, exit 0; пустой файл → то же, exit 0.
- `python3 docs/agents/check-links.py` по изменённым `.md`: новых битых ссылок нет. Найдены только старые битые ссылки `docs/agents/reports/SPINNER-COMPONENT.md` (строки 13, 20, 21, 22, 25) — подтверждено сравнением с базовым деревом (идентичный вывод до правок), не эти задачи.
- `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` → BUILD SUCCESSFUL, exit 0, 16m 16s (запуск в переднем плане, `--no-daemon`); предупреждения компилятора в `SyncSheetStateTest.kt` — существующие, не из правок этой задачи.

## Не проверено / риски

- Шаблоны ловят только версию личного сервера; другие формы имени сервера в тестах и комментариях продукта не покрыты — рекомендация расширить `local/privacy-patterns.txt`.
- Смещение времени без префикса «UTC» не ловится шаблоном часовой пояс (в отчётах осталось одно такое написание вне находок).
- `docs/10-roadmap.md:271` — искажённая строка от предыдущей чистки (троекратное «Google TV, 4K HDR»); вне находок этой задачи, не правилось.
- `docs/checks/17-ui-checks.md:245` — «проверено на .13»: обрезанный адрес от предыдущей чистки; шаблон требует полный адрес, находкой не является, оставлено как есть.
- Аппаратная проверка не выполнялась (→ A02, не проверено); эмулятор и физический ТВ не трогались.

## Изменённые файлы

- `AGENTS.md`
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/details/DetailsProbe.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/playback/DolbyVisionBaseLayer.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/SettingsMenuStatusTest.kt`
- `docs/09-quality.md`
- `docs/10-roadmap.md`
- `docs/11-decisions.md`
- `docs/16-reference-torrstream.md`
- `docs/agents/audit.md`
- `docs/agents/prompts/executor.md`
- `docs/agents/reports/A10-LIC.md`
- `docs/agents/reports/A48.md`
- `docs/agents/reports/A60-4.md`
- `docs/agents/reports/A60-5.md`
- `docs/agents/reports/A60-6.md`
- `docs/agents/reports/FLAKY-SYNC-P3.md`
- `docs/agents/reports/LANG-CACHE-RESET.md`
- `docs/agents/reports/LIC-SCREEN-P2.md`
- `docs/agents/reports/P2-BATCH-A60.md`
- `docs/agents/reports/REV-FLAKY-SYNC-P3.md`
- `docs/agents/reports/REV-SWITCH-PROMPT-LOADING-2.md`
- `docs/agents/reports/REV-SWITCH-PROMPT-LOADING.md`
- `docs/agents/reports/SETTINGS-ROWS.md`
- `docs/agents/reports/SMALL-BATCH-2.md`
- `docs/agents/reports/SPINNER-COMPONENT.md`
- `docs/agents/reports/SWITCH-PROMPT-LOADING.md`
- `docs/agents/reports/SWITCH-PROMPT-PROGRESS-REUSE.md`
- `docs/agents/reviews/REV-A10-LIC.md`
- `docs/agents/reviews/REV-A60-4-2.md`
- `docs/agents/reviews/REV-A60-4-3.md`
- `docs/agents/reviews/REV-A60-4-4.md`
- `docs/agents/reviews/REV-A60-4-5.md`
- `docs/agents/reviews/REV-A60-4.md`
- `docs/agents/reviews/REV-A60-5-2.md`
- `docs/agents/reviews/REV-A60-5.md`
- `docs/agents/reviews/REV-A60-6-2.md`
- `docs/agents/reviews/REV-A60-6.md`
- `docs/agents/reviews/REV-LANG-CACHE-RESET.md`
- `docs/agents/reviews/REV-LIC-SCREEN-P2.md`
- `docs/agents/reviews/REV-P2-BATCH-A60.md`
- `docs/agents/reviews/REV-SETTINGS-ROWS.md`
- `docs/agents/reviews/REV-SMALL-BATCH-2.md`
- `docs/agents/reviews/REV-SPINNER-COMPONENT.md`
- `docs/agents/reviews/REV-SWITCH-PROMPT-PROGRESS-REUSE-2.md`
- `docs/agents/reviews/REV-SWITCH-PROMPT-PROGRESS-REUSE-3.md`
- `docs/agents/reviews/REV-SWITCH-PROMPT-PROGRESS-REUSE.md`
- `docs/agents/tasks/P0-audit.md`
- `docs/checks/17-ui-checks.md`
- `docs/checks/19-design-implementation.md`
- `docs/research/02-research.md`
- `docs/research/embedded-torrent-engine.md`
- `docs/research/torrstream-releases-2026-12.md`
- `docs/reviews/A41-CLOSE.md`
- `docs/reviews/A48.md`
- `docs/reviews/A58-POLISH.md`
- `docs/reviews/AUTOPICK-BALANCE.md`
- `docs/reviews/AUTOPICK-SPEED.md`
- `docs/reviews/COMPAT-RESYNC-PORT.md`
- `docs/reviews/DRIVE-ROOT-CACHE.md`
- `docs/reviews/EMBEDDED-STATS-V2.md`
- `docs/reviews/PLAYER-EXIT-FLASH.md`
- `docs/reviews/PLAYER-RESILIENCE.md`
- `docs/reviews/REVIEW-LEFTOVERS.md`
- `docs/reviews/SEARCH-NOTICE-LAYOUT.md`
- `docs/reviews/SYNC-B2-COLD-CACHE.md`
- `docs/reviews/SYNC-FRESHNESS-CORE.md`
- `docs/reviews/SYNC-FRESHNESS-WIRING.md`
- `tools/check-privacy.py`
- `docs/agents/reports/PRIVACY-RECLEAN.md`