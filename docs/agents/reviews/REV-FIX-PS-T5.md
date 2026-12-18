# REV-FIX-PS-T5: ревью исправлений Д1/Д2 PS-T5

> Дата: 2026-12-07. Ветка `contributor/fix-ps-t5-login`, база `a999f9847e45e098b98f0f258f47c6e7904bfdb1`, HEAD ревью `a27566c`. Вход: [Д1/Д2](../reports/PS-T5.md#дефекты), [отчёт автора](../reports/FIX-PS-T5.md). Новый тест ревьюера — коммит `a27566c`; код продукта не менялся.

## Вердикт

**merge после правок** — Д1 и Д2 реализованы и проходят сборку/тесты, но остались две P2 (гонка открытия панели при живом отзыве и непокрытая мутация сброса флага отзыва) и одна P3 (случайно закоммиченные корневые npm-артефакты).

## Критерии приёмки

| Пункт задачи | Статус | file:line |
| --- | --- | --- |
| Отметка «Нужен вход» без секретов, DEVICE, не SHARED | выполнено | `providers/sync/plasma-sync/.../PlasmaSyncProvider.kt:18-30,77-82`; строка `sign-in-required` не содержит секретов; `docs/22-sync-contract.md:48` — DEVICE; Keystore-обёртка `app-tv/.../AndroidCredentialFile.kt:15-48` |
| Отметка переживает перезапуск | выполнено | `PlasmaSyncProvider.kt:43-50` (`restore()` → `REAUTH_REQUIRED`); тесты `PlasmaSyncControllerTest.kt:326-334`, `PlasmaSyncIdentityTest.kt:194-198` |
| Снимается только новым входом или «Выйти на этом ТВ» | выполнено | перезапись при входе `PlasmaSyncProvider.kt:71-75`, очистка `PlasmaSyncProvider.kt:99`; других вызовов `vault.clear()` нет |
| Нет петли (повторное «сервер отключил» не перебивает вопрос) | выполнено для SIGN_OUT | `PlasmaSyncFlow.kt:362-365,430-434`; тест `PlasmaSyncFlowTest.kt:491-508`. Для LOADING — см. находку 1 |
| Строка «Выйти на этом ТВ» в форме после отзыва | выполнено | `PlasmaSyncPanel.kt:241-244`; фокус `PlasmaSyncPanel.kt:227-230`; диалог `PlasmaSyncPanel.kt:74-81` |
| UI-статус «Нужен вход» в меню | выполнено | `SettingsScreen.kt:129-137,326-330`; `SyncMenuStatusTest.kt:1-18`; мутация M4 поймана. Для гонки открытия — находка 1 |
| Тесты ловят мутации ключевой логики | частично | M1, M2, M4 пойманы; M3 выжила — находка 2 |
| Прогоны `test`, `assembleDebug`, `lintDebug` | выполнено | раздел «Прогоны» |
| Эмулятор в задании не требуется | не запускался | по заданию; скриншоты автора просмотрены |

## Находки

### 1. P2 | ВЕРОЯТНО | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncPanel.kt:50-54`, `PlasmaSyncFlow.kt:136-158,362-369`

**Сценарий → результат.** Отзыв приходит в момент, когда панель ещё открывается (`state.step == LOADING`, `saved()` ждёт DataStore). `PlasmaSyncPanel.kt:54` вызывает `flow.serverRevoked()`, но `PlasmaSyncFlow.kt:364-365` пропускает все шаги, кроме `CONNECTED`/`SIGN_OUT`. После этого `open()` продолжается с неизменным параметром `reauth = false` (`PlasmaSyncFlow.kt:136,150`): `actions.signedIn` уже false, поэтому открывается поиск сервера (`SELECT`). Пользователь видит список серверов без блока `warning` «Нужен вход» и без строки «Выйти на этом ТВ», хотя провайдер уже в `REAUTH_REQUIRED`; повторный вызов эффекта при смене шага на `SELECT` также ничего не делает. Это нарушает строку ДС (`docs/design/18-design-system.md:424`): панель отозванного ТВ открывается сразу на входе.

**Свидетельство.** Временный probe-тест с отложенным `saved()` (`CompletableDeferred`), который в момент `LOADING` вызывал `flow.serverRevoked()`, а затем проверял ожидаемое состояние: `ReauthOpenRaceProbeTest > revoke during open is lost FAILED — java.lang.AssertionError at ReauthOpenRaceProbeTest.kt:33` (`BUILD FAILED in 5s`, exit 1; лог `/tmp/rev-fix-ps-t5-race-probe-expected.log`). До замены утверждений тот же тест зафиксировал фактическое состояние `step=SELECT, revoked=false, check=None` (`BUILD SUCCESSFUL in 3s`, exit 0; лог `/tmp/rev-fix-ps-t5-race-probe.log`). Probe удалён: оставлять в дереве тест, фиксирующий дефектное поведение, нельзя. Steelman: «комбинация `LaunchedEffect(reauth, state.step)` повторит вызов при смене шага» — опровергнут: повтор попадает в тот же фильтр `step != CONNECTED && step != SIGN_OUT`.

**Что исправить (критерий).** При любом `REAUTH_REQUIRED` панель должна открываться на форме входа с предупреждением и строкой выхода независимо от того, когда пришёл отзыв — до или после асинхронного `saved()`; отложенный отзыв во время `LOADING` не должен теряться.

### 2. P2 | ПОДТВЕРЖДЕНО | `app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/PlasmaSyncFlow.kt:342`

**Сценарий → результат.** Убираем `revoked = false` из `showConnected()`: после отзыва → нового входа (`step=CONNECTED`, но флаг `revoked` остаётся true) сервер снова отклоняет уже новый грант при открытой панели. `serverRevoked()` (`PlasmaSyncFlow.kt:364`) возвращается из-за `current.revoked == true`; панель остаётся в «Подключено», форма «Нужен вход» не открывается. При этом все 601 тест `:app-tv:testDebugUnitTest` проходят (`BUILD SUCCESSFUL in 9s`, exit 0, лог `/tmp/rev-fix-ps-t5-M3.log`) — тесты не ловят сброс флага, который и защищает от этого сценария. Steelman: «автор уже проверил повторный отзыв мутацией „Повторное «сервер отключил» перебивает вопрос о выходе“» — нет, та мутация проверяет обратную ветку (удаление early return на `SIGN_OUT`, тест `PlasmaSyncFlowTest.kt:449-462`), а не сброс флага при входе.

**Свидетельство.** Добавленный тест `app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/ReauthRelapseTest.kt:39-52` (коммит `a27566c`) проходит на исправленном коде (`BUILD SUCCESSFUL in 15s`, exit 0) и падает при мутации M3: `ReauthRelapseTest > a second revoke after a new sign-in reopens the sign-in form FAILED — java.lang.AssertionError at ReauthRelapseTest.kt:40` (`BUILD FAILED in 1s`, exit 1, лог `/tmp/rev-fix-ps-t5-probe-mutated.log`).

**Что исправить (критерий).** Тест должен падать при удалении сброса `revoked` при успешном входе: после повторного отзыва панель обязана снова показывать форму входа с «Нужен вход».

### 3. P3 | ПОДТВЕРЖДЕНО | `package.json:1`, `pnpm-lock.yaml:1`, `node_modules/.modules.yaml:15`, `node_modules/.pnpm-workspace-state-v1.json:1` (коммит `35101ca`)

**Сценарий → результат.** В дифф попали файлы, созданные случайным `npm init`/`pnpm` в корне: `package.json` — шаблон `no test specified`, `pnpm-lock.yaml` — `importers: .: {}`, `.modules.yaml` содержит machine-specific `storeDir: ~/.local/share/pnpm/store/v11`. Сборка их не использует: Gradle читает `remote-web/package.json` и `remote-web/pnpm-lock.yaml` (`app-tv/build.gradle.kts:32,43`), а `.gitignore` игнорирует только `remote-web/node_modules/`. Свежий клон получает мусор в репозитории; локальный `pnpm install` в корне перезаписывает отслеживаемые файлы.

**Свидетельство.** `git log --name-status a999f98..HEAD -- node_modules package.json pnpm-lock.yaml` → `A node_modules/.modules.yaml`, `A node_modules/.pnpm-workspace-state-v1.json`, `A package.json`, `A pnpm-lock.yaml` в коммите `35101ca`; `git show a999f98:package.json` → `fatal: path 'package.json' exists on disk, but not in ...`.

**Что исправить (критерий).** В диффе задача только по D1/D2 — удалить эти четыре файла из индекса, оставив рабочую веб-конфигурацию в `remote-web/`.

## Прогоны

| Команда | Код | Время | Ключевые строки |
| --- | --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug --offline` (до добавления теста ревьюера) | 0 | 44,731 с | `BUILD SUCCESSFUL in 44s`; 205 tasks; XML-итог 971 тест, 0 падений, 5 пропущено; lint-отчёт `Lint Report: 42 warnings and 1 hint`, 0 ошибок |
| тот же набор `--offline` после коммита `a27566c` | 0 | 1м10,035 с | `BUILD SUCCESSFUL in 1m 9s`; XML-итог 972 теста, 0 падений, 5 пропущено; lint 42/1, 0 ошибок |
| `./gradlew :app-tv:testDebugUnitTest :providers:sync:plasma-sync:test --offline --rerun` | 0 | 7,065 с | `BUILD SUCCESSFUL in 6s`; 601 + 36 тестов, 0 падений (из XML) |
| `./gradlew :app-tv:testDebugUnitTest --tests '*ReauthRelapseTest*' --offline` (новый тест, без мутации) | 0 | ~15 с | `BUILD SUCCESSFUL in 15s` |
| `./gradlew :app-tv:testDebugUnitTest --tests '*ReauthRelapseTest*' --offline` (с M3) | 1 | ~1 с | `ReauthRelapseTest > … FAILED`, `AssertionError at …:40` |

Флаг `--offline` добавлен к командам контракта: AAR и Node уже в кеше, сетевые загрузки не нужны. Gradle 9.9.1, `--stop` не выполнялся.

## Мутации

Каждая вносилась по одной, прогон `:app-tv:testDebugUnitTest :providers:sync:plasma-sync:test --offline` (M4 — адресно `:app-tv:testDebugUnitTest --tests '*SyncMenuStatusTest*'`), затем `git checkout -- <файл>`; дерево чистое, кроме коммита теста.

| # | Мутация | Результат |
| --- | --- | --- |
| M1 | `PlasmaSyncTokenVault.load()`: убрать `takeUnless { it == SIGN_IN_REQUIRED }` | ПОЙМАНА: `PlasmaSyncIdentityTest > theProviderForgetsTheTokenAndAsksForASignIn FAILED` (`SyncFailure`), exit 1, 9,159 с |
| M2 | `restore()`: при `grant == null` всегда `DISCONNECTED` | ПОЙМАНА: `PlasmaSyncControllerTest > a revoked TV still asks for a sign-in after restarts FAILED` + `PlasmaSyncIdentityTest > theProviderForgetsTheTokenAndAsksForASignIn FAILED`, exit 1, ~5 с |
| M3 | `showConnected()`: убрать `revoked = false` | **ВЫЖИЛА**: `BUILD SUCCESSFUL`, 601 тест, exit 0, ~9 с → находка 2 |
| M4 | `syncMenuStatus()`: поставить `enabled` раньше `needsSignIn` | ПОЙМАНА: `SyncMenuStatusTest > a pending sign-in outweighs an enabled provider FAILED`, exit 1, ~1 с |

Дополнительно: добавленный тест `ReauthRelapseTest` ловит M3 (показано выше); все мутации продукт-кода откачены.

## Визуальная проверка

Эмулятор по заданию не нужен; смотрел три снимка автора глазами: `../reports/FIX-PS-T5/after-restart.png`, `sign-in-form.png`, `menu.png`. Сравнивал с `docs/design/design/screens/settings-sync-server-password.html`, `settings-sync.html`, `settings-profiles.html` и текстом ДС `docs/design/18-design-system.md:421-424`.

- Сетка/отступы/размеры: левое меню ровное, правая панель ~640 dp, строки и кнопки соответствуют образцу; обрезки и наложений нет. Артефактов браузера нет (снимки эмулятора).
- Состояния: меню «Синхронизация» — оранжевая точка + «Нужен вход»; панель — «Нужен вход», «Выйти на этом ТВ» с видимым фокусом (белая обводка), «Подключить»/«Проверить». Скопированных состояний из образца («Всё синхронизировано», зелёная точка) в отозванном состоянии нет.
- Ровно один фокус, ровно одно выделение раздела; «Выйти на этом ТВ» написана одинаково и в меню, и в панели; иконка ключа у блока `warning` соответствует смыслу.
- Самое длинное имя устройства (`e2e-tv`) и адрес `10.0.2.2:18081` помещаются, переносов/обрезки нет. Читаемость с дивана → A02, не проверено.
- Новых компонентов/токенов в UI-диффе нет: используются `SettingRow`, `StatusNote`, `PlasmaColors`, `PlasmaSpace` (`PlasmaSyncPanel.kt:227-244`). Находка 1 — динамическое состояние, не вёрстка.

## Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — exit 0, 971 тест, 5 пропущено, lint 42/1 | Совпало: 971/5/0 на её дереве, отчёт lint «42 warnings and 1 hint», exit 0; после добавления теста ревьюера — 972 теста |
| «все 8 мутаций пойманы» | Не опровергнуто: перечисленные автором мутации отличаются от M3; моя M3 выжила, но это не его строка таблицы. См. находку 2 |
| Эмулятор `tv34`, `SCENARIO PASSED` | Не проверял: по заданию эмулятор не нужен; скриншоты просмотрены |

## Вопросы (без доказательства)

- ТВ, отозванный старой сборкой, после обновления останется «Только это устройство» — автор упоминает это сам; отдельной миграции в диффе нет.
- Онбординг с отозванным ТВ пультом не проходился (тот же `PlasmaSyncPanel`, так что вопрос только к сценарию).

## Вне объёма

Д3 (версия образа сервера `v0.1.0`) — репозиторий `plasma-media/plasma-sync`, этим диффом не задействуется.

## Что не проверено

- Эмулятор/физический ТВ и живой отзыв (по заданию; скриншоты автора — единственный визуальный источник).
- Реальный сервер `v0.1.0`, `revoke-restart.sh`, журналы Keystore и отсутствие пароля в файлах — не запускались.
- Live-тесты провайдеров (нет внешних переменных); совместимость со старыми сборками.
