# REV-SETTINGS-ROWS: ревью строк настроек

- **Ветка:** `settings-rows-owner-decision` (база `6f16b451`, 4 коммита: `f126af0d`..`2d076303`)
- **Автор:** Codex · **Дата ревью:** 2026-12-15
- **Задание:** `.orchestration/queue/85-settings-rows.md` · **Отчёт автора:** [SETTINGS-ROWS.md](../reports/SETTINGS-ROWS.md)

## 1. Вердикт

**merge** — блокирующих дефектов (P0/P1) не найдено; все пункты контракта и решения владельца 2026-12-14 реализованы корректно, сборка/lint/тесты приложения и компиляция androidTest проходят (единичное падение в общем гейте — несвязанный флак `SecondTvDatasetSwitchTest` в `:providers:sync:google-drive:test`, изолированно прошёл).

## 2. Критерии приёмки

| Пункт контракта | Статус | Ссылки |
| --- | --- | --- |
| «Следующая серия» («Воспроизведение»): `SwitchRow`, по умолчанию ВКЛ; выкл — карточка без отсчёта и без автозапуска | выполнено | `SettingsRepository.kt:169,242,514`, `PlaybackSection.kt:102-103`, `PlaybackScreen.kt:379,697,700-728` |
| «Статус просмотра на постерах» («Интерфейс»): `SwitchRow`, по умолчанию ВКЛ; выкл — на постерах нет отметки и полосы, в «Продолжить просмотр» прогресс остаётся | выполнено | `SettingsRepository.kt:170,243,515`, `InterfaceSection.kt:54-55`, `PlasmaShell.kt:140`, `PosterCard.kt:13-15,30`, `MediaArtworkCard.kt:209-231`, `HomeScreen.kt:212-220` |
| Обе настройки профильные и синхронизируются как остальные настройки профиля (только в профильной секции `settings`) | выполнено | `SettingsRepository.kt:169-170,205,394,623-625`, `Protocol.kt:151-152`, `SharedAddressTest.kt:26-28,40-43` |
| Строки RU/EN, только токены `:ui:design` | выполнено | `values/strings.xml:280-283`, `values-en/strings.xml:274-277`, `PlaybackSection.kt:102-103`, `InterfaceSection.kt:54-55` |
| Тесты поведения (отсчёт выключен; метки на постерах скрыты) и запись/чтение настройки профиля | частично (JVM-чтение не покрыто, `ProfilesProbe` не запускался) | `SettingsRowsTest.kt:12-29`, `SharedAddressTest.kt:26-43`, `ProfilesProbe.kt:136-140,166` |
| «Скрывать просмотренное» — после R1, по умолчанию ВЫКЛ; убрано из `settings-interface.html`, добавлено в `docs/10-roadmap.md` | выполнено | `docs/10-roadmap.md:37`, `docs/design/design/screens/settings-interface.html` |
| «Язык описаний» — не делать (язык профиля задаёт интерфейс и описания); убрано из макета | выполнено | `docs/11-decisions.md:10`, `docs/design/18-design-system.md:333`, `docs/design/design/screens/settings-interface.html` |
| HDR/DV (после A02), Звук на ресивер (A29), Канал обновлений и Журнал QR (A37) — убраны из макетов и зафиксированы | выполнено | `docs/11-decisions.md:10`, `docs/design/18-design-system.md:330,334`, `settings-player.html`, `settings-about.html` |
| Документы точечно: `docs/11-decisions.md`, ДС 8.5, макеты, `docs/10-roadmap.md`; ссылки целы | выполнено | `docs/11-decisions.md:10`, `docs/design/18-design-system.md:330,333-334,377`, `docs/10-roadmap.md:37` (`check-links.py` exit 0) |

## 3. Находки

- **P2 | ПОДТВЕРЖДЕНО | `app-tv/src/test/kotlin/app/plasmatv/tv/settings/SettingsRowsTest.kt:12-18` (`SettingsRepository.kt:514-515`)**
  - **Сценарий → результат:** поломка чтения `NEXT_EPISODE_AUTO_PLAY` и `POSTER_WATCH_STATUS` из `sharedValues` в `SettingsRepository.settingsFor` (подмена на константы `true`) не ловится ни одним JVM-тестом; `SettingsRowsTest.defaultsAndProfileSync` проверяет только значения по умолчанию конструктора `AppSettings` и наличие ключей в `SharedSchema.profileSettings`, а `ProfilesProbe` на эмуляторе не запускался.
  - **Свидетельство:** мутация M3 (`SettingsRepository.kt:514-515` → `true`) прошла весь набор `./gradlew :app-tv:testDebugUnitTest` (exit 0, 51 с).
  - **Что исправить:** покрыть чтение/запись (например, вынести/протестировать чтение из `sharedValues` и `sharedValue(def, "false")` в JVM-тесте или прогнать `ProfilesProbe` на `tv34`).

- **P3 | ПОДТВЕРЖДЕНО | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/InterfaceSection.kt:54-55`, `PlaybackSection.kt:102-104`, `docs/design/design/screens/settings-interface.html`, `settings-player.html`**
  - **Сценарий → результат:** в `InterfaceSection.kt:55` для «Статус просмотра на постерах» задана иконка `PlasmaIcon.Display` (третья строка с одинаковой иконкой экрана в разделе), тогда как в макете `settings-interface.html` используется галочка (`✓`, в `:ui:design` уже есть `PlasmaIcon.Check`). Также порядок двух строк в макетах расходится с кодом и ДС 8.5: в `settings-player.html` «Субтитры» выше «Следующей серии», а в `settings-interface.html` «Статус просмотра на постерах» выше «Меньше анимации».
  - **Свидетельство:** сопоставление рендеров `settings-interface.html` / `settings-player.html` с `InterfaceSection.kt:52-55`, `PlaybackSection.kt:102-104` и `docs/design/18-design-system.md:330,333`.
  - **Что исправить:** на усмотрение автора — заменить иконку на `PlasmaIcon.Check` и выровнять порядок строк между кодом/ДС и макетами.

## 4. Прогоны

| Команда | Код выхода | Время | Ключевой вывод |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 1 | 935 с (15м 35с) | `:app-tv:testDebugUnitTest` (FROM-CACHE), `:app-tv:assembleDebug`, `:app-tv:lintDebug`, `:app-tv:compileDebugAndroidTestKotlin`, `:core:sync:test` и остальные модули — PASS; 1 падение в `:providers:sync:google-drive:test` (`SecondTvDatasetSwitchTest.the second TV offline during the switch is asked after the old generation is pruned`, `AssertionError` на строке 534) |
| `./gradlew :providers:sync:google-drive:test --tests '*SecondTvDatasetSwitchTest.the second TV offline during the switch is asked after the old generation is pruned' --rerun-tasks` | 0 | 8 с | `BUILD SUCCESSFUL` — изолированный повтор прошёл (несвязанный флак симуляции под нагрузкой) |
| `./gradlew :app-tv:testDebugUnitTest --tests '*SettingsRowsTest' --tests '*SharedAddressTest' --rerun-tasks` | 0 | 39 с | `BUILD SUCCESSFUL` — свежий некешированный прогон всех тестов ветки |
| `python3 docs/agents/check-links.py docs/11-decisions.md docs/10-roadmap.md docs/design/18-design-system.md docs/design/design/screens/settings-interface.html docs/design/design/screens/settings-player.html docs/design/design/screens/settings-about.html` | 0 | <1 с | без ошибок |

## 5. Мутации

| ID | Файл и строка | Поломка | Прогон | Результат |
| --- | --- | --- | --- | --- |
| M1 | `app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt:697` | В `shouldCountNextEpisode` убрано `enabled &&` (`reliable && !stopped`) | `:app-tv:testDebugUnitTest --tests '*SettingsRowsTest' --tests '*SharedAddressTest'` | УБИТА (`SettingsRowsTest.disabledAutoPlayNeverCounts`, exit 1, 4 с) |
| M2 | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/components/PosterCard.kt:15` | В `posterWatchState` возвращается `watch` без проверки `enabled` | `:app-tv:testDebugUnitTest --tests '*SettingsRowsTest' --tests '*SharedAddressTest'` | УБИТА (`SettingsRowsTest.disabledPosterStatusHidesWatchedAndProgress`, exit 1, 8 с) |
| M3 | `app-tv/src/main/kotlin/app/plasmatv/tv/data/SettingsRepository.kt:514-515` | Чтение `nextEpisodeAutoPlay` и `posterWatchStatus` из `sharedValues` заменено на `true` | `:app-tv:testDebugUnitTest` (весь набор) | **ВЫЖИЛА** (exit 0, 51 с) → находка P2 |
| M4 | `core/sync/src/main/kotlin/app/plasmatv/core/sync/Protocol.kt:152` | Из исключения в `SharedSchema.settings` убран `"playback.nextEpisodeAutoPlay"` (допуск в общую секцию `settings`) | `:app-tv:testDebugUnitTest --tests '*SettingsRowsTest' --tests '*SharedAddressTest'` | УБИТА (`SharedAddressTest`, строка 42, exit 1, 5 с) |

## 6. Визуальная проверка

Сняты headless-скриншоты 1920×1080 через Firefox для всех трёх изменённых HTML-макетов (`settings-interface.html`, `settings-player.html`, `settings-about.html`) и просмотрены глазами; сопоставлены между собой и с `docs/design/18-design-system.md`:

- **Сетка, отступы, шрифты, переключатели:** соответствуют ДС; оба переключателя («Статус просмотра на постерах», «Следующая серия») в состоянии `aria-checked="true"` (лавандовый трек `#C7B6F7`).
- **Выделение и фокус:** на каждом экране ровно один выбранный пункт раздела слева и ровно одна фокусная строка справа; посторонних состояний нет.
- **Иконки:** в макетах иконки соответствуют смыслу строк (галочка у «Статус просмотра на постерах», «следующий трек» у «Следующая серия»); в коде `InterfaceSection.kt:55` стоит `PlasmaIcon.Display` вместо `PlasmaIcon.Check` (см. P3).
- **Длинные русские подписи:** «Статус просмотра на постерах», «Полоса прогресса и отметка «просмотрено»», «Предлагать за 30 с до конца · автозапуск через 10 с» помещаются в одну строку без обрезки и наложений.
- **Отложенные строки:** «Язык описаний и названий», «Скрывать просмотренное в рядах», «HDR и Dolby Vision», «Звук на ресивер», «Канал обновлений», «Журнал для отчёта об ошибке» отсутствуют на рендерах.

## 7. Честность отчёта автора

| Заявление в `SETTINGS-ROWS.md` | Факт |
| --- | --- |
| Два профильных переключателя включены по умолчанию и синхронизируются через профильную схему | Подтверждено кодом и тестами (`SharedAddressTest`, M4). |
| При выключении автозапуска карточка без таймера; при выключении статуса отметки/полосы на постерах скрыты, прогресс в «Продолжить просмотр» остаётся | Подтверждено чтением `PlaybackScreen.kt`, `PosterCard.kt`, `MediaArtworkCard.kt`, `HomeScreen.kt` и мутациями M1/M2. |
| Общий гейт не был доведён до конца (исчезновение Gradle daemon) | Подтверждено; в нашем полном прогоне демон не падал, все задачи приложения и модулей прошли, кроме несвязанного флака `SecondTvDatasetSwitchTest`. |
| `ProfilesProbe` не запускался; снимки эмулятора, фокус и длинное название в приложении не проверены | Честно отмечено автором, расхождений нет. |

## 8. Вопросы и вне объёма

- **Вопросы:** нет.
- **Вне объёма:** флак `SecondTvDatasetSwitchTest.the second TV offline during the switch is asked after the old generation is pruned` в `:providers:sync:google-drive:test` под нагрузкой общего прогона (изолированно прошёл за 8 с).

## 9. Что не проверено и почему

- Эмулятор `tv34` (`ProfilesProbe`, живая проверка UI, фокуса, длинных названий и переключения настроек на экране) — не запускался по явному запрету в задании ревью.
- Физический ТВ (целевой ТВ, аппаратная приёмка и читаемость с дивана) — вне объёма (→ A02, не проверено).
