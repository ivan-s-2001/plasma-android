# A53 — настройки с телефона

> **Архив.** Исторический документ от 2026-11-30. Не нормативен: действующие правила — [телефон](../15-phone-remote.md), [задача](../agents/tasks/A15-4.md). Отменённые выводы перечислены в [11-decisions → Отменено](../11-decisions.md#отменено).

Ветка `contributor/w5-a53`, база A50 `8f017cf`. Реализация написана самостоятельно, новых внешних библиотек нет; подключён существующий JVM-модуль `:remote:server` к приложению. Разметка ТВ не менялась: вынесены функции валидации адреса и вызов проверки TorrServer. Схема содержит только разрешённые до Q15 поля; состав всего реестра ниже. Подписи и ограничения принадлежат `SettingDefinition`, телефон получает их в v1.

## Запись и безопасность

Координатор разрешил расширить `SettingsRepository` и регистрацию в `AppContainer` (ответ на `msg_9bd8c8408c12`, 2026-11-30). Его уточнение: смешанные DEVICE+SHARED пакеты разрешены, валидация до всех записей, SHARED одной Room-транзакцией, DEVICE одним edit DataStore; при IO-сбое второй записи сообщить применённые/неприменённые ключи. Поэтому гарантируется отсутствие записи при ошибке валидации, но полной транзакции между Room и DataStore нет. Использован существующий `INTERNAL`; отдельного `details` в A50 нет, списки ключей передаются в безопасном `message`, без значений. Ошибка шифрования происходит до записи Room. Очистка секрета требует подтверждения; пустая запись не заменяет очистку.

Секреты сохраняются существующим `SecretStore` (Android Keystore/AES-GCM). Схема, ответы и события содержат только флаг `set`. Пробы используют тот же движок/провайдер и возвращают только статус, перехватывают ошибки без текста исключений, ограничены 15 с и отменяются вместе с вызовом. URL в ответах очищаются от user info/query/fragment; редактируемые URL TorrServer/proxy отвергают эти компоненты по правилам редактора ТВ. Секретные аргументы A50 имеют redacted `toString`.

`AppContainer.remoteSettings` — отдельный A50 backend без транспорта. `createRemoteSettingsHandler` принимает общую ревизию/снимок профиля для композиции с A52; A52 должен делегировать эти команды и объединить события; транспорт A51 владеет epoch/sequence. Отдельный backend не является полным снимком каталога/плеера: соответствующие поля пусты. По обновлённому после ревью A50 контракту дедупликация команд принадлежит транспорту (10 минут), backend выдаёт BackendEvent и BackendSnapshot без курсора. Уведомления settings.changed могут объединяться до последней ревизии для медленного подписчика; итоговая ревизия не теряется.

## Реестр

PROFILE в таблице — фактическое размещение SHARED в пространстве активного профиля (`SharedSchema.profileSettings`); исходный `SettingScope` ключей не менялся. Порядок разделов: CATALOG, SEARCH, TORRSERVER, PLAYBACK, SYNC, INTERFACE; отдельного раздела пульта нет. SEARCH использует специализированный список/редактор `search.servers.*`, SYNC — `sync.connect`, без произвольной записи JSON/токенов.

| Ключ | Раздел | Scope | Secret | remoteWritable |
| --- | --- | --- | --- | --- |
| `tmdb.proxyUrl` | CATALOG | SHARED | нет | true |
| `torrserver.url` | TORRSERVER | SHARED | нет | true |
| `torrserver.user` | TORRSERVER | DEVICE | нет | true |
| `torrserver.password` | TORRSERVER | DEVICE | да | true |
| `playback.playerPackage` | PLAYBACK | DEVICE | нет | true |
| `playback.frameRateAuto` | PLAYBACK | DEVICE | нет | true |
| `autopick.enabled` | PLAYBACK | PROFILE | нет | true |
| `autopick.quality` | PLAYBACK | PROFILE | нет | true |
| `autopick.voices` | PLAYBACK | PROFILE | нет | true |
| `autopick.voiceLanguage` | PLAYBACK | PROFILE | нет | true |
| `autopick.minSeeders` | PLAYBACK | PROFILE | нет | true |
| `autopick.allowHdr` | PLAYBACK | PROFILE | нет | true |
| `autopick.subtitles` | PLAYBACK | PROFILE | нет | true |
| `ui.language` | INTERFACE | PROFILE | нет | true |
| `ui.reducedMotion` | INTERFACE | SHARED | нет | true |
| `ui.screensaverMinutes` | INTERFACE | DEVICE | нет | true |
| `reco.useHistory` | INTERFACE | PROFILE | нет | true |
| `reco.resetAt` | INTERFACE | PROFILE | нет | true |
| `tmdb.credential` | — | DEVICE | да | false, Q15 |
| `catalog.adapter` | — | DEVICE | нет | false, служебный |
| `search.lastAdapter` | — | DEVICE | нет | false, служебный |
| `ui.recentSearches` | — | DEVICE/профиль | нет | false, служебный |
| `search.servers` | SEARCH | SHARED | нет | false для generic update; команды списка |
| `search.jacred.url` | — | SHARED | нет | false, legacy editor |
| `search.jacred.apiKey` | — | DEVICE | да | false, legacy editor |
| `search.jackett.url` | — | SHARED | нет | false, legacy editor |
| `search.jackett.apiKey` | — | DEVICE | да | false, legacy editor |
| `search.server.<id>.apiKey` | SEARCH | DEVICE | да | отдельные secret.set/clear, только свой Jackett |

`autopick.voices` передаётся нативным JSON-массивом (тип list), остальные значения — примитивы. Подписи — LocalizedText { ru, en }, статус раздела — ConnectionReason; использован обновлённый контракт A50 `d4bdb42`. Ограничения вариантов языка, качества, переводов, субтитров, сидов и заставки соответствуют доступным на ТВ вариантам. `reco.resetAt` — неотрицательный timestamp в строке. Секреты синхронизации и startup-политика профилей не добавлены; вопросы Q15 и профилей не решаются этой задачей.

## Проверки

Все команды выполнялись 2026-11-30 в этом worktree. Инструменты: OpenJDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Coroutines 1.11.0, Serialization 1.13.0, Room 2.8.5, DataStore 1.3.0, adb 1.0.41 (37.0.0p1); версии зависимостей не менялись.

Промежуточные прогоны выявили отсутствие новых golden fixtures (exit 1, 21 с), ошибки компиляции адаптера (exit 1, 37 с), невалидный UUID в тестовом профиле (exit 1, 27 с). Исправлены фикстуры, возвращаемый Unit/межмодульный smart cast и UUID. Один промежуточный полный прогон (exit 1, 1 мин 33 с) выявил внутренний сбой ExperimentalDetector lint (`Unexpected owner function: null`); вложенное исключение вынесено на верхний уровень без подавления проверок.

После обновления A50 до `d4bdb42` выполнена адаптация к BackendEvent/BackendSnapshot, LocalizedText, JSON-массивам и SettingsTestTarget/ConnectionReason. Прогон `./gradlew :app-tv:testDebugUnitTest :remote:server:test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` прошёл (exit 0, 2 мин 11 с); `./gradlew test :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` прошёл (exit 0, 1 мин 19 с); `./gradlew :app-tv:assembleDebug` — exit 0, 5 с. После следующего merge main добавлено поле `playback.frameRateAuto`; результаты заключительного прогона ниже.

Промежуточный запуск нескольких собственных Gradle-процессов в одном worktree вызвал сбой classpath snapshot (exit 1, 50 с); последующие прогоны выполнялись последовательно. Два варианта навигации пробника (accessibility и ввод) не подтвердили открытие листа авторизации; production-навигация не менялась. Для проверки маски тестовый host выводит те же нативные `OptionSheet`/`SettingField`, что приватный лист `TorrServerSection`, с реальными данными `SettingsRepository`; это проверка компонента, не прохождение навигации пультом.

Заключительная проверка 2026-11-30 (09:30–09:33, UTC), после merge `main` и `contributor/w5-a50`:

| Команда / носитель | Результат | Exit / время |
| --- | --- | --- |
| `./gradlew :app-tv:testDebugUnitTest test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug --no-configuration-cache --no-watch-fs` | BUILD SUCCESSFUL; приложение — 412 тестов, протокол — 12, ошибок/пропусков в этих двух наборах нет | 0 / 1 мин 55 с |
| `adb -s emulator-5586 install -r app-tv/build/outputs/apk/debug/app-tv-debug.apk` и аналогично `app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk` | Success | 0 |
| `adb -s emulator-5586 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.settings.RemoteSettingsProbe` | PASS: смешанный пакет URL+логин, secret.set, шифротекст Keystore, settings.get только с флагом, нативное поле с маской | 0 / 8,51 с (Python subprocess/time.monotonic, также проверен текст PASS) |
| `adb -s emulator-5586 logcat -d`, затем поиск фиктивного значения из probe скриптом Python | совпадений 0, значение не печаталось | 0 |
| `python3 docs/agents/check-links.py docs/15-phone-remote.md docs/checks/a53-remote-settings.md`; `git diff --check` | ошибок нет | 0 |
| `adb -s emulator-5586 emu kill` | OK, собственный tv34 остановлен | 0 |

[Снимок нативного поля в тестовом host, tv34 1920×1080](a53-auth-host-tv34.png): пароль после записи командой показан восемью точками, фокус видим на строке логина. Открытие приватного листа с пульта не подтверждено этим снимком. Перед окончательным прогоном дополнительный тест ключа из одних пробелов падал (exit 1, 40 с); итоговый обработчик отклоняет такой ключ до хранилища и не очищает ранее заданный. Аргументы команд серверов имеют redacted `toString`, включая URL с user info.

## Ограничения

Настоящие TorrServer/Jackett/Google OAuth не использовались; проверки подключения подтверждены фейковыми адаптерами. Полная интеграция с сервером A51, мостом A52 и формами A56/A22 проверяется после объединения их веток; транспорта HTTP/WS в этой задаче нет. Визуальная приёмка новых экранов не применима: разметки не менялись. API 28 и физический Google TV, 4K HDR, реальный телефон, HDR/DV/AFR и читаемость с дивана → A02, не проверено.

## Изменённые файлы

- `app-tv/build.gradle.kts`: зависимость от существующего протокольного модуля.
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/SettingsRepository.kt`: метаданные и пакетная remote-запись.
- `app-tv/src/main/kotlin/app/plasmatv/tv/remote/settings/`: обработчик, адаптер и общие проверки.
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`: регистрация.
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt`: вызовы общих проверок.
- `app-tv/src/test/kotlin/app/plasmatv/tv/remote/settings/RemoteSettingsTest.kt`: восемь сценариев.
- `app-tv/src/androidTest/kotlin/app/plasmatv/tv/remote/settings/RemoteSettingsProbe.kt`, `app-tv/src/androidTest/AndroidManifest.xml`: эмуляторный probe.
- `remote/server/src/main/kotlin/app/plasmatv/remote/protocol/ProtocolRegistry.kt` и `SearchSettingsModels.kt`: аддитивные команды списка; схема берётся из обновлённого A50.
- `remote-web/src/protocol/v1.ts`, `remote-web/fixtures/v1/commands/`: соответствующие TS-типы и fixtures.
- `docs/15-phone-remote.md`, этот отчёт: формат и ограничения.
- `docs/checks/a53-auth-host-tv34.png`: маска нативного поля в тестовом host.
