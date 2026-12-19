# 202 · Режимы источника TMDB — отчёт

Дата работы: 2026-12-20.

## 1. Пункты приёмки (задание 202)

| Пункт | Статус | Evidence |
| --- | --- | --- |
| Режимы «Авто / Только напрямую / Один источник» отдельно для API и изображений, по образцу JacRed | выполнено | `providers/catalog/tmdb/.../TmdbCatalogProvider.kt` (`TmdbSourceMode`, режимные кандидаты, `getWithFailover`); тесты `TmdbModesTest` (10) |
| DIRECT/CHOSEN без тихого отката на зеркала | выполнено | DIRECT — только `api.themoviedb.org` / `image.tmdb.org`; CHOSEN — ровно один хост; `tmdbImageRouting(...).failover == false` для обоих; тесты `TmdbModesTest`, `TmdbImageFailoverTest` |
| AUTO — текущее поведение без изменений | выполнено | порядок кандидатов байт-в-байт прежний; тест «Авто без изменений» в `TmdbModesTest`; регрессия полного `./gradlew test` |
| Свой URL изображений: только HTTPS, та же проверка что у API-поля, TMDB-ключ никогда туда не уходит | выполнено | `SettingField` + `cleanTmdbProxy` на чтении; ключ прикладывается только к выбранному API-хосту (`tmdbConfigurationKey`); отклонение `http://` подтверждено на эмуляторе (скриншот 20); юнит-тесты `TmdbModesSettingsTest` |
| Миграция: существующие пользователи остаются на AUTO, свой API-URL сохраняется | выполнено | отсутствующий режим → AUTO; тесты `TmdbModesSettingsTest` (5) |
| UI без новых токенов/литералов вне `:ui:design`; строки ru+en | выполнено | `TmdbProxySection.kt` по образцу `SearchServersSection.kt` (StatusCard + FilterChips, SettingRow с бейджами «свой»/«манифест»/«Выбран», OptionSheet, пикер-лист); `values/strings.xml`, `values-en/strings.xml`; `check-i18n-literals.py` → 0 |
| Схема телефона не изменилась | выполнено | новые ключи вне allowlist `settingMetadata` → не remoteWritable; тест `RemoteSettingsTest` (14) |
| appVersion 1.1.1; точечные правки документов | выполнено | `app-tv/build.gradle.kts`; `docs/10-roadmap.md`, `docs/32-search-plan.md`; «О себе» на эмуляторе показывает 1.1.1 |
| Дополнение владельца 2026-12-20: отдельного верхнего раздела «Прокси TMDB» нет — пункт внутри настроек выбранного провайдера каталога, видим только при TMDB; крошки «Каталог › Прокси TMDB»; «Назад» возвращает фокус на строку | выполнено | `SettingsScreen.kt` (раздел удалён из `Section`, страница-шелл под CATALOG, Back-обработчик, запрос фокуса на первый контрол страницы), `TmdbProxySection.kt` (`parent`-крошки, `TmdbProxyNav`), `CatalogSection` (строка-пункт с суммой режима); тесты `TmdbProxyPlacementTest` (3), `SettingsMenuRhythmTest`; `[решение](11-decisions.md#решения)` |

## 2. Прогоны (команда → код выхода → время)

- `./gradlew :providers:catalog:tmdb:test` → 0 → 5.8s.
- `./gradlew test` → первый полный прогон 13m5s упал только на новых тестах режимов TMDB; после правки → 0 → 1m3s.
- `./gradlew :app-tv:assembleDebug` → 0 → 23s; `./gradlew :app-tv:assembleDebugAndroidTest` → 0.
- `./gradlew :app-tv:lintDebug` → 0 → 1m34s.
- `python3 tools/services-manifest.py verify` → 0.
- `python3 tools/check-privacy.py` → 0, 0 находок (повторно перед коммитом отчёта).
- `python3 tools/check-i18n-literals.py` → 0.
- `python3 docs/agents/check-links.py` по изменённым документам → 0.
- Адресные после правки фикстуры: `TmdbModesSettingsTest` (5), `TmdbImageFailoverTest` (4), `SharedAddressTest` (2), `RemoteSettingsTest` (14), `TmdbModesTest` (10) → 0.
- После дополнения о размещении: `./gradlew test` → 0; `:app-tv:assembleDebug` → 0; `:app-tv:lintDebug` → 0; `services-manifest.py verify` → 0; `check-i18n-literals.py` → 0; `check-links.py` по изменённым документам → 0; `check-privacy.py` → первый прогон 1 (паттерн #10 — имя ветки в отчёте), после правки отчёта → 0.
- `:app-tv:testDebugUnitTest --tests '*TmdbProxyPlacementTest' --tests '*Settings*'` → 0; `:app-tv:testDebugUnitTest --tests '*TmdbModesSettingsTest' --tests '*TmdbImageFailoverTest' --tests '*SharedAddressTest' --tests '*RemoteSettingsTest' --tests '*TmdbModesTest'` → 0.

## 3. Мутации (после коммитов, откат `git checkout -- <файл>`)

- M1: кандидаты DIRECT → `autoApi()` → `TmdbModesTest` BUILD FAILED (23s).
- M2: свой URL изображений больше не первый в AUTO → `TmdbModesTest` 10 completed, 1 failed.
- M3: миграция AUTO → DIRECT → `TmdbModesSettingsTest` 5 completed, 1 failed.
- M4: маршрутизация DIRECT-изображений → авто-список → **первоначально выжила**: фикстура манифеста совпадала с дефолтом TMDB, мутация не наблюдаема. Правка фикстуры (хост манифеста отличается от дефолта) → мутация поймана (1 failed). Коммит `77baec39`.
- После откатов дерево чистое; финальный адресный прогон всех тестов режимов → 0.

## 4. Дефекты, найденные проверкой

- M4 выжила из-за фикстуры, равной дефолту (правило executor §3.6: фикстуры должны отличаться от дефолтов) — исправлено в `TmdbModesSettingsTest.kt`, коммит `77baec39`.
- `852e4068`: снята повторная HTTPS-проверка CHOSEN-хоста в провайдере — слой настроек уже очищает через `cleanTmdbProxy`, а тесты с MockWebServer используют `http`; проверка HTTPS остаётся на слое настроек.

## 5. Визуальная проверка (эмулятор `tv34`, образ Android 34 TV)

- `adb devices` до работы: пусто; свой экземпляр закрыт после задачи (`adb devices` пусто).
- Запуск требует `QT_QPA_PLATFORM=xcb` (первый запуск упал, exit 134 — отсутствует wayland-плагин Qt); бут 14.3s.
- Установлен debug-APK (`app.plasmatv.tv.debug`); диалог Google Drive снят через «Continue without syncing».
- Секция «Прокси TMDB» в AUTO: чипы режимов, строки манифеста с бейджами; фокус виден на каждом шаге D-pad (чип «Авто» → RIGHT), все строки API и изображений пройдены (скриншоты 27–32).
- API «Только напрямую»: одна строка, статус меню «Только напрямую», карточка своих изображений с уведомлением и поле Image URL (скриншоты 09–10).
- CHOSEN: пикер-лист с фокусом на первой строке; выбор `imagetmdb.com` → бейдж «Выбран» и карточка «Один источник» (скриншоты 12–13); живая строка изображений «Working · 203 ms» на выбранном хосте — Coil переписывает устаревший URL `image.tmdb.org` (скриншот 33).
- Валидация URL: `http://` отклонено — красная рамка и подсказка про `https://` (скриншот 20).
- Персистентность: после перезапуска приложения список настроек показывает «Только напрямую» (скриншот 25); режимы возвращены в AUTO (скриншоты 26, 38).
- Секция JacRed снята рядом — идентичная визуальная система (скриншот 39). «О себе» показывает 1.1.1.
- Второй прогон после дополнения владельца о размещении (скриншоты `/tmp/opencode/plasma-202b/`, 01–14): корень настроек без «TMDB proxy» (05); страница «Каталог» с пунктом «TMDB proxy» и суммой режима — «Auto», затем «Direct only» после переключения, затем снова «Auto» (06, 07, 10, 13, 14); вложенная страница с крошками «Catalog › TMDB proxy» и фокусом на чипе «Auto» при открытии (11); «Назад» возвращает фокус на строку, что открыла страницу (12).
- Первый вход на вложенную страницу показал дефет фокуса: фокус оставался на строке списка разделов. Исправлено запросом фокуса на первый контрол страницы (`LaunchedEffect(tmdbProxyPage)` по образцу `autoPickPage`); после правки фокус на чипе «Auto» подтверждён скриншотом 11.
- Реальный TMDB-ключ не использовался; физические ТВ не трогались. Скриншоты 01–39 в `/tmp/opencode/plasma-202/`, 01–14 в `/tmp/opencode/plasma-202b/` (вне репозитория).

## 6. Что НЕ проверено

- Аппаратная приёмка на физическом ТВ → A02, не проверено.
- Live-тесты провайдеров пропущены (переменные окружения не заданы).
- Визуальная проверка русской локали не выполнялась (локаль устройства английская); русские строки есть в `values/`.
- Диалоговый ввод URL на эмуляторе капризен (экранная клавиатура перехватывает D-pad); путь отклонения подтверждён через кнопку Done и повторный D-pad-проход, логика валидации покрыта юнит-тестами (`cleanTmdbProxy` + общий `validate`).

## 7. Риски и вопросы

Блокирующих нет. Коммиты задачи — на рабочей ветке 202; не пушились, релиз не собирался. Новые ключи настроек SHARED-скоупа не экспонируются на телефон (вне allowlist `settingMetadata`).

## 8. Версии инструментов

JDK 21; Android SDK (эмулятор AVD `tv34`); Gradle wrapper из `gradle/`; pnpm/Node не затрагивались.

## 9. Изменённые файлы

`providers/catalog/tmdb/src/{main,test}/.../{TmdbCatalogProvider.kt,TmdbModesTest.kt}`, `app-tv/src/main/kotlin/app/plasmatv/tv/{data/{SettingsRepository.kt,TmdbArtwork.kt,services/TmdbImageFailover.kt},di/AppContainer.kt,ui/settings/{TmdbProxySection.kt,SettingsScreen.kt}}`, `app-tv/src/{main/res/values,main/res/values-en}/strings.xml`, `app-tv/build.gradle.kts`, `app-tv/src/test/.../{TmdbModesSettingsTest.kt,SharedAddressTest.kt,services/TmdbImageFailoverTest.kt,ui/settings/{TmdbProxyPlacementTest.kt,SettingsMenuRhythmTest.kt}}`, `core/sync/src/main/.../Protocol.kt`, `docs/{10-roadmap.md,32-search-plan.md,11-decisions.md}`, `docs/reviews/TMDB-SOURCE-MODES-202.md`.