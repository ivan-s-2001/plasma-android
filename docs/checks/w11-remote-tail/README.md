# Хвост пульта телефона — 2026-12-01

> **Архив.** Исторический документ от 2026-12-01. Не нормативен: действующие правила — [пульт телефона](../../15-phone-remote.md). Отменённые выводы перечислены в [реестре решений](../../11-decisions.md#отменено).

Добавлено управление профилями в существующий лист телефона: создание, имя (1–20 кодовых точек), цвет с превью аватара, редактирование с текущим ПИН, удаление и снятие ПИН с отдельным подтверждением. Неизменённая форма не отправляется; последний профиль нельзя удалить; поля ПИН очищаются после ответа и при уходе из формы. Ошибки проходят через общий обработчик, команды — через общий Api с expectedProfileRevision и confirmed в конверте. Смена ревизии закрывает лист существующим ProfileHost.

Протокол A50, TS-типы, четыре пары фикстур и мост A52 уже содержали все четыре команды. Мост использует ProfileRepository с revision guard, общим лимитом ПИН, проверкой последнего профиля и сохранением языка при его отсутствии; повторной реализации не добавлено. Сквозной instrumentation-прогон расширен режимом profiles.

CSP дополнена только origin актуального TMDB-прокси; настройки читаются при каждом HTTP-ответе без перезапуска сервера. Из URL исключаются путь и query, URL с credentials, неподдерживаемой схемой или недопустимым синтаксисом не расширяют политику. default-src/connect-src прежние. Юнит-тесты проверяют заголовок реального CIO после смены и очистки прокси, а также недопустимые URL.

## Проверки

Все команды ниже выполнены 2026-12-01. JDK 21, Gradle 9.9.1; Node 24.15.0 / pnpm 12.5.1 из кеша проекта, Kotlin/AGP и остальные зависимости не менялись.

| Команда / носитель | Результат | Время |
| --- | --- | --- |
| `pnpm --dir remote-web install --frozen-lockfile` | exit 0 | менее 1 с |
| `pnpm --dir remote-web build` | exit 0, production build и TypeScript | около 1 с |
| `pnpm --dir remote-web test` | exit 0, 26 файлов / 362 теста | 11,04 с |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | exit 0, BUILD SUCCESSFUL | 7 с; финальный повтор 650 мс |
| `./gradlew :app-tv:assembleDebugAndroidTest` | exit 0, BUILD SUCCESSFUL | 1 мин 1 с |
| `adb -s emulator-5606 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` и установка androidTest APK | exit 0, Success | около 30 с суммарно |
| `adb -s emulator-5606 shell am instrument -w -e mode profiles app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.RemoteServerProbe` — эмулятор tv34 | exit 0, RemoteServerProbe OK: profile create/update/delete/clearPin, confirmation and stale revision over HTTP | менее 90 с |
| `python3 docs/agents/check-links.py docs/15-phone-remote.md` | exit 0 | менее 1 с |
| `git merge main`, `git diff --check` | exit 0, Already up to date; ошибок whitespace нет | менее 1 с |

Первый Gradle-прогон: exit 1, 38 с — в новом тесте использован отсутствующий kotlin.test; исправлено на существующий JUnit. Следующий прогон: exit 1, 2 мин 42 с — существующий HttpTransportTest упал с CancellationException при отзыве WebSocket; следующий полный прогон прошёл без изменений кода отзыва. Этот единичный нестабильный результат не скрыт, повторяемость отдельно не исследовалась.

tv34 запущен только на выделенном порту 5606 с `-read-only -no-snapshot-save -no-window`; после прогона `adb -s emulator-5606 emu kill` — exit 0. local.properties скопирован из разрешённого источника, в коммит не включён; значения не печатались. Gradle daemon не останавливался.

## Визуальная проверка

Orca Chromium, mock demo, 390 × 844: создание профиля с длинным русским именем и выбором цвета прошло, profile.changed закрывает лист; снятие ПИН выполнено только после подтверждения. Консоль без ошибок приложения.

| Экран | Артефакт | Сверка |
| --- | --- | --- |
| Создание профиля | [create-profile.png](create-profile.png) | поля, аватар и кнопки доступны; русское имя без разрыва |
| Редактирование / подтверждение снятия ПИН | [clear-pin-confirm.png](clear-pin-confirm.png) | лист прокручивается; подтверждение расположено после формы |

Проверен phone-profile.html: это макет переключения профиля, формы управления там нет. Пиксельная приёмка новых форм ±4 pt не заявляется: отдельного макета нет; существующие строки переключения и компоненты листа переиспользованы. Новый список управления добавлен ниже переключения.

## Ограничения

Полный сценарий телефон → ТВ проверен instrumentation через HTTP; браузерные действия проверены с mock, а не с LAN физического телефона. Android Chrome / iOS Safari, читаемость с дивана, физический Google TV, 4K HDR → A02, не проверено. Фактическое получение artwork внешнего HTTP-прокси не проверялось; заголовок и его динамическое обновление проверены настоящим CIO.

Изменены RemoteServerController, RemoteServer и новый ContentSecurityPolicy с тестом; ProfileEditor, ProfileSheet, profile.css; mock/tv и его тест; RemoteServerProbe; точечная строка спецификации CSP и этот отчёт со скриншотами. Существующие чужие untracked node_modules/package.json/pnpm-lock.yaml в корне не тронуты.
