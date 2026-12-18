# A38-ATTR: атрибуция TMDB в «О приложении»

Дата: 2026-12-14. Ветка: `contributor/q-a38`, база `82d28c1a` (main). Основание: строка A38
[дорожной карты](../../10-roadmap.md), решение 2026-11-29 [TMDB: бесплатное приложение, атрибуция
и прокси](../../11-decisions.md#tmdb-бесплатное-приложение-атрибуция-и-прокси-владелец-2026-11-29),
макет [settings-about.html](../../design/design/screens/settings-about.html), условия TMDB —
[README ассета](../../design/brand/third-party/tmdb/README.md).

## Итог

Блок атрибуции уже реализован в main — изменений продуктового кода не потребовалось. Добавлен
тест, фиксирующий требования атрибуции: notice в обеих локалях и не пустой, RU текст совпадает
с макетом, EN содержит обязательную формулировку TMDB, логотип в приложении совпадает с
официальным бренд-ассетом. Статус A38 в дорожной карте не менялся («в работе»).

## Что найдено (пункт 1 — проверено, не изменено)

- Блок в «Настройки → О приложении»: [AboutSection.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/AboutSection.kt)
  рисует логотип `R.drawable.tmdb_logo_primary_short` и notice `R.string.tmdb_attribution`
  (текст по языку профиля, `rememberProfileText`). Добавлен коммитом `339904b4` (2026-12-07),
  доработками A38 от 2026-12-02 ([отчёт](../../checks/a38/report.md)) и A41 ([отчёт](A41-TMDB.md)).
- Логотип — официальный ассет TMDB Primary short (blue), предоставлен владельцем 2026-12-06,
  побайтовая сверка с [Logos & Attribution](https://www.themoviedb.org/about/logos-attribution)
  записана в [README](../../design/brand/third-party/tmdb/README.md). VectorDrawable в репозитории
  повторяет SVG побайтово: контур (1684 символа), область рисования 190.24×81.52 и три остановки
  градиента `#90cea1 → #3cbec9 → #00b3e5` совпадают (сверено скриптом, 2026-12-14). Ассет есть в
  репозитории, запасной текстовый вариант не требовался.
- Текст RU в `values/strings.xml` совпадает с текстом уведомления макета `settings-about.html`
  (тест сравнивает их напрямую). Текст EN в `values-en/strings.xml` содержит формулировку TMDB
  «This product uses the TMDB API but is not endorsed or certified by TMDB.»; в docs/*.md эта
  английская строка не записана — источник формулировки: условие задачи и строка ресурсов.
- Логотип TMDB уже менее заметен логотипа Plasma (A41 проверено на tv34, 2026-12-06).

## Что сделано (пункт 2 — тест)

Новый файл [TmdbAttributionTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TmdbAttributionTest.kt),
5 тестов, образцы из репозитория (`TvStrings`, `HomeUiLanguageTest`, `HomeMockGeometryTest`):

1. `tmdb_attribution` есть в `values/` и `values-en/`, обе строки не пустые;
2. RU текст равен тексту уведомления в макете `settings-about.html`;
3. EN текст содержит обязательную формулировку TMDB;
4. `AboutSection.kt` рисует notice и логотип, ассет drawable существует;
5. контур drawable совпадает с контуром бренд-ассета TMDB.

Красная проверка (поведение уже было в main, поэтому тест проверял отсутствие строки):
имя EN-строки временно переименовано в `tmdb_attribution_tmp` — `./gradlew
:app-tv:testDebugUnitTest --tests '*TmdbAttribution*'` дал exit 1, 4 падения; строка восстановлена
`git checkout` — exit 0, 5 тестов, 0 падений (`TEST-app.plasmatv.tv.ui.settings.TmdbAttributionTest.xml`).

## Проверки 2026-12-14

| Команда | Результат |
| --- | --- |
| `./gradlew test` | exit 0, 51 с, BUILD SUCCESSFUL (141 tasks) |
| `./gradlew :app-tv:assembleDebug` | exit 0, 18 с, BUILD SUCCESSFUL; APK `app-tv/build/outputs/apk/debug/app-tv-debug.apk` содержит `res/drawable/tmdb_logo_primary_short.xml` |
| `./gradlew :app-tv:lintDebug` | exit 0, 34 с; 0 ошибок, 52 предупреждений, ни одного про TMDB-атрибуцию |

Логи: `/tmp/opencode/gate-test.log`, `gate-asm.log`, `gate-lint.log` (локальные, не поставляются).

## Не проверено

- Эмулятор не запускался (занят по условию задачи); визуальная проверка блока на ТВ — A41 уже
  проверена на tv34 2026-12-06, повтор не выполнялся.
- Аппаратный прогон (Google TV, 4K HDR) — этап R1.HW / A02, не выполнялся.

Инструменты: OpenJDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Compose BOM 2026.09.00;
зависимости не изменялись.

## Изменённые файлы

- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TmdbAttributionTest.kt` — новый тест, коммит `4ae08ae3`;
- `docs/agents/reports/A38-ATTR.md` — этот отчёт.

Продуктовый код, ресурсы, макеты и дорожная карта не изменялись; push не выполнялся.