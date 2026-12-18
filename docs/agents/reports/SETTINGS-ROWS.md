# SETTINGS-ROWS — 2026-12-14

Добавлены два переключателя профиля: автозапуск следующей серии и статус просмотра на постерах; оба включены по умолчанию и передаются через профильную схему синхронизации. При отключении автозапуска карточка остаётся без таймера; при отключении статуса отметки и полосы на постерах скрываются, прогресс в «Продолжить просмотр» остаётся. Строки локализованы RU/EN. Решение владельца, ДС, дорожная карта и макеты обновлены; отложенные строки убраны из макетов.

Проверки (2026-12-14):

- Красный тест `./gradlew :app-tv:testDebugUnitTest --tests '*SettingsRowsTest'`, 19:53:33, exit 1, 18 с: отсутствовали новые ключи и функции.
- Тот же тест после реализации, exit 0, 29 с: значения по умолчанию, область синхронизации, правила таймера и статуса.
- `python3 docs/agents/check-links.py docs/11-decisions.md docs/10-roadmap.md docs/design/18-design-system.md docs/design/design/screens/settings-interface.html docs/design/design/screens/settings-player.html docs/design/design/screens/settings-about.html`, exit 0.
- Первый общий прогон `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin`, 19:55:45–20:00:19, прерван: 1087 тестов приложения, один устаревший тест точного списка ключей упал; список обновлён без ослабления проверки. APK и компиляция Android-тестов выполнены до прерывания.
- Второй тот же общий прогон, 20:00:24–20:03:42, прерван (exit 130) после выполнения тестов приложения, `assembleDebug`, `lintDebug` и `compileDebugAndroidTestKotlin`: тест `DriveCloudCapTest` сообщил об AssertionError, параллельно выполнялась длительная симуляция.
- `./gradlew :providers:sync:google-drive:test --tests '*DriveCloudCapTest.the question asks nothing and the answer downloads each object exactly once'`, 20:03:48, exit 0, 2 с: отдельный повтор прошёл.
- Третий общий прогон, 20:04:01–20:07:40, exit 1: Gradle daemon неожиданно исчез во время тестов Google Drive. Общий гейт не пройден; причина исчезновения не установлена.

Инструменты: OpenJDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21; Node 24.15.0 и pnpm 12.5.1 для сборки веб-каркаса.

`adb devices` показал `emulator-5632 device`; по условию tv34 занят, эмулятор не запускался и не останавливался. Инструментальная проверка записи и изоляции настроек профиля добавлена в `ProfilesProbe`, но не запускалась; снимки, визуальное сравнение, фокус и длинное название не проверены. Читаемость с дивана и аппаратные характеристики → A02, не проверено. Реальные облака, аккаунты и ТВ не использовались.

Файлы: настройки и профильная схема синхронизации, экран плеера, карточка постера, строки настроек и RU/EN ресурсы, JVM и Android тесты, решения, дорожная карта, ДС и три макета настроек.

## Доработка после ревью и слияние с main — 2026-12-15

Выполнено в ветке `sr-merge` (от `settings-rows-owner-decision`):

1. Влита `review-settings-rows` (`docs/agents/reviews/REV-SETTINGS-ROWS.md`, fast-forward).
2. Влита `main` (`b9dbcb60`); конфликты в `PosterCard.kt`, `values/strings.xml`, `values-en/strings.xml` и `docs/11-decisions.md` разрешены с сохранением поведения обеих сторон.
3. Закрыт **P2**: в `SettingsRepository.kt` выделены `sharedSettingsValues` и `readProfileSettings`, в `SettingsRowsTest.readsProfileAutoPlayAndPosterStatusFromSharedRecords` проверено чтение `NEXT_EPISODE_AUTO_PLAY` и `POSTER_WATCH_STATUS` через `sharedValue(..., "false")` и изоляция по профилю. Временная мутация M3 (подмена строк чтения на `true`) убита падением `SettingsRowsTest` (`AssertionError at SettingsRowsTest.kt:52`, exit 1).
4. Закрыт **P3**: в `InterfaceSection.kt` иконка «Статус просмотра на постерах» заменена на `PlasmaIcon.Check`; в `settings-interface.html` и `settings-player.html` порядок строк выровнен с кодом и ДС 8.5.

Проверки (2026-12-15):

- `python3 docs/agents/check-links.py docs/11-decisions.md docs/10-roadmap.md docs/design/18-design-system.md docs/design/design/screens/settings-interface.html docs/design/design/screens/settings-player.html docs/design/design/screens/settings-about.html` — exit 0.
- `./gradlew :app-tv:testDebugUnitTest --tests '*SettingsRowsTest'` — exit 0, 1 с (после отката M3).
- Первый общий прогон `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` — exit 1, 12м 39с: все модули, `assembleDebug` и `compileDebugAndroidTestKotlin` прошли, в `:app-tv:testDebugUnitTest` (1157 тестов) упал 1 несвязанный тест `SwitchWatcherTest.settings ask about the foreign group after re-login from a worker authorization pause` (`AssertionError at SwitchWatcherTest.kt:273`).
- Изолированный повтор `./gradlew :app-tv:testDebugUnitTest --tests '*SwitchWatcherTest'` и повторный общий гейт `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` — exit 0, 1м 1с (гейт 52 с).

Не проверено: эмулятор `tv34` (`ProfilesProbe`, живой UI/фокус), скриншоты макетов через Chrome, физический ТВ (→ A02, не проверено).
Изменённые файлы: `SettingsRepository.kt`, `SettingsRowsTest.kt`, `PosterCard.kt`, `InterfaceSection.kt`, `values/strings.xml`, `values-en/strings.xml`, `docs/11-decisions.md`, `settings-interface.html`, `settings-player.html`, `docs/agents/reviews/REV-SETTINGS-ROWS.md`, `docs/agents/reports/SETTINGS-ROWS.md`.
