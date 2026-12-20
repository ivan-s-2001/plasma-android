# Задача 214: ENGINE-NO-PROFILES — убран профиль раздачи

> **Статус:** выполнена 2026-12-20
> **Ветка:** `engine-no-profiles` (локально `alternativniy/engine-no-profiles`)
> **Решение:** [2026-12-20, владелец: профиль раздачи встроенного движка](../11-decisions.md#2026-12-20-владелец-профиль-раздачи-встроенного-движка)

## Что сделано

- **Код движка:** `EmbeddedEngineOptions` — удалён параметр `profile` и enum `EmbeddedTorrentProfile`; `EmbeddedEngineConfig` всегда передаёт `NuvioTorrentProfile.Balanced` (фиксированная конфигурация); `EmbeddedEngineOptionsBundle` — без поля профиля.
- **Настройки приложения:** `EngineSettings` — без поля профиля, `options(port, portMapping)`; `SettingKeys.ENGINE_PROFILE` («torrent.profile») удалён из ключей и из `ALL` — старые сохранённые значения игнорируются без ошибок, ключ больше не пишется; `EngineParamsPage` — строка «Профиль раздачи» и `profileName()` удалены; `SettingsScreen` — сводка строки без «· Balanced»; строки `engine_profile`/`engine_profile_detail` и лишний `%2$s` в `engine_params_summary_*` убраны из `values/strings.xml` и `values-en/strings.xml`.
- **Синхронизация:** «torrent.profile» — DEVICE-scope, никогда не был в `SharedSchema.settings` (проверено в `core/sync/.../Protocol.kt`) и не remoteWritable — старые клиенты не ломаются; миграция не нужна.
- **Тесты:** `EngineSettingsTest` (переписан: дефолты, значения доходят до options, неизвестное значение → дефолт, старый профиль игнорируется, ключ не пишется/не синхронизируется/не правится с телефона — включая проверку `"torrent.profile" !in SharedSchema.settings` и `!in SettingKeys.ALL`); `EmbeddedEngineConfigTest` (профиль всегда Balanced); `EmbeddedEngineClientTest` (позиционные опции без профиля).
- **UI-пробы (androidTest):** `EngineSettingsUiProbe` — шаги без профиля, сводки «Кеш 256 МиБ · отдача без лимита» / «Кеш 128 МиБ · отдача выключена», `up(3)` попадает на «512 МиБ»; `EmbeddedEngineProbe`, `TorrentBufferingProbe` — без аргумента профиля.
- **Макет:** `docs/design/design/screens/settings-engine.html` — удалена строка профиля в состояниях 1 и 2; из сводки состояния 3 убрано «· Balanced» (контентное правка под строку кода, не раскладка).
- **Документы:** `docs/06-torrents.md` (фиксированный Balanced + ссылка), `docs/11-decisions.md` (новый пункт 2026-12-20; пункт 3 решения 2026-12-07 зачёркнут со ссылкой → «Отменено»; строка в таблице «Отменено»), `docs/design/18-design-system.md` 8.5 (строка SegmentedTabs убрана, ссылка на решение).
- **Попутно (пред-существующая поломка на базе ветки):** в `EngineSettingsUiProbe` три устаревших ожидания «Торрент-движок» в списке секций заменены на фактический заголовок «Торрент» (`settings_section_torrent`, не менялся этим диффом) — без этого обязательная эмуляторная проверка не запускалась.

## Проверки (все на 2026-12-20, JDK 21, Gradle 9.9.1)

| Команда | Код выхода | Время | Результат |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0 | 1m 48s | BUILD SUCCESSFUL |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` (повтор на финальном состоянии после правок проб) | 0 | 19s | BUILD SUCCESSFUL |
| `./gradlew :app-tv:assembleDebugAndroidTest` | 0 | — | собрано |
| `pnpm --dir remote-web test` | — | — | не запускался: `remote-web` не менялся, профиль там не отображается (проверено grep) |
| `python3 tools/check-privacy.py` | 0 | 6s | 0 hits |
| `python3 tools/check-i18n-literals.py` | 0 | 0.2s | ок |
| `python3 tools/check-focus-rules.py --only settings-engine` | 0 | 4.5s | нарушений 0 |
| `python3 docs/agents/check-links.py docs/06-torrents.md docs/11-decisions.md docs/design/18-design-system.md` | 0 (после создания этого отчёта) | <1s | ссылки ок |
| Эмулятор `tv34` (`emulator -avd tv34 -no-window -no-boot-anim -no-snapshot-save`, `emulator-5554`): установка debug + androidTest APK, `am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.ui.settings.EngineSettingsUiProbe` | -1 (RESULT_OK) | 38s | 37/37 шагов прошли |

### Эмулятор: скриншоты против макета

- `EngineSettingsUiProbe` снимает страницы в `files/engine-ui/` (взяты `engine-entry`, `engine-page`, `engine-page-bottom`, `engine-busy`, `engine-busy-long-title`); макет отрендерен `firefox --headless --window-size=1920,1280` по обновлённому `settings-engine.html`.
- Сравнение карточек правой колонки (границы по яркости пикселей, x=870 и x=1700): макет [(218,316), (384,574), (642,746), (760,864), (878,982)] против эмулятора [(228,320), (387,570), (637,741), (755,859), (873,977)] — сдвиг ≤ 10 px при высоте 1280 при разном масштабе рендера (1080p-экран против окна браузера); структурно совпадает: 5 карточек, строки «Кеш», «Отдача», «Порт BitTorrent», «Проброс порта UPnP / NAT-PMP», строки «Профиль раздачи» нет ни в макете, ни на скриншоте. Точный ±4 dp по абсолютным координатам не выводим из разных масштабов рендера — сравнение структурное (порядок, состав строк, отсутствие профиля); это зафиксировано как ограничение, не как пройденный точный замер.
- Фокус: на каждом шаге пробы фиксируется видимый фокус (`focus(...)` сверяет текст сфокусированного элемента); порядок стрелок/OK/«Назад» после удаления строки проверен шагами «down lands on upload, the removed profile row is gone», «up lands on the chosen size without the removed row», «left from the first size returns to the section», «Back returns to the row that opened the page».
- Эмулятор остановлен (`adb -s emulator-5554 emu kill`); физический ТВ `192.168.0.8:5555` не тронут, все команды adb — только `-s emulator-5554`.

### Мутации (проверка, что тесты ловят поломки)

| Мутация | Ожидание | Результат |
| --- | --- | --- |
| `EmbeddedEngineConfig`: `torrentProfile = NuvioTorrentProfile.Soft` | `EmbeddedEngineConfigTest` падает | BUILD FAILED ✓ |
| `SettingsRepository`: ключ `ENGINE_PROFILE` возвращён в `ALL` | `EngineSettingsTest > the profile key is not written, synced or edited from the phone` падает | BUILD FAILED, 1 из 6 ✓ |
| `Protocol.kt`: «torrent.profile» добавлен в `SharedSchema.settings` | тот же тест падает | BUILD FAILED, 1 из 6 ✓ |

Все мутации откачены; итоговое состояние проверено повторным полным прогоном Gradle (код выхода 0).

## Не проверено

- Физический ТВ, HDR/DV/AFR, декодирование — не предмет задачи (→ A02).
- Точный ±4 dp скриншот-против-макета в абсолютных единицах — ограничения масштаба рендера (см. выше); структура совпадает.
- Live-сервисы (TMDB/JacRed/TorrServer) — не запускались, переменные не заданы.
- `pnpm --dir remote-web test` — не запускался (нет изменений в `remote-web`).
- Бэнч-скрипты `engine/embedded/bench/run.sh` передают `-e profile BALANCED` — оставлены как есть; проба теперь лишний аргумент игнорирует (не нормативный путь).

## Изменённые файлы

`engine/embedded/src/main/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineOptions.kt`, `EmbeddedEngineConfig.kt`, `EmbeddedEngineOptionsBundle.kt`;
`app-tv/src/main/kotlin/app/plasmatv/tv/data/EngineSettings.kt`, `SettingsRepository.kt`;
`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/EngineParamsPage.kt`, `SettingsScreen.kt`;
`app-tv/src/main/res/values/strings.xml`, `values-en/strings.xml`;
`app-tv/src/test/kotlin/app/plasmatv/tv/data/EngineSettingsTest.kt`;
`engine/embedded/src/test/kotlin/app/plasmatv/engine/embedded/EmbeddedEngineConfigTest.kt`, `EmbeddedEngineClientTest.kt`;
`app-tv/src/androidTest/kotlin/app/plasmatv/tv/ui/settings/EngineSettingsUiProbe.kt`, `EmbeddedEngineProbe.kt`, `TorrentBufferingProbe.kt`;
`docs/design/design/screens/settings-engine.html`;
`docs/06-torrents.md`, `docs/11-decisions.md`, `docs/design/18-design-system.md`;
`docs/reviews/ENGINE-NO-PROFILES.md` (этот отчёт).
