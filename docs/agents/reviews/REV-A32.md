# REV-A32 — Яндекс Диск

**Вердикт: merge после правок.** В сборке с Client ID и без секрета сохранённый грант всё ещё запускает обмен. Ещё одна находка касается пересекающихся запросов в общем обработчике `Retry-After`.

Ревью от 2026-12-07. Команда `git merge contributor/onedrive-sync-provider` перенесла ветку ревью с `fec7e5c` на `1841225` fast-forward. A32 проверена от `45c473d`, FIX-A31 — по `48d8c2e`. Отдельного файла задачи A32 и предыдущего ревью A32 нет. Критерии взяты из строки A32 в [дорожной карте](../../10-roadmap.md), [API провайдеров](../../28-sync-provider-api.md), [спецификации Яндекс Диска](../../34-yandex-oauth.md) и поручения на ревью.

## Критерии приёмки

В ссылках на код `yandexdisk/`, `objectstore/`, `onedrive/` обозначают пакеты провайдеров в `providers/sync/`, `tv/` — пакет приложения `app.plasmatv.tv`.

| Пункт | Результат | Свидетельство |
| --- | --- | --- |
| Device flow и production endpoint | Выполнено | `yandexdisk/YandexDeviceOAuth.kt:63–94,135–139`. Живой `/device/code` вернул `https://ya.ru/device`, интервал 5 с, срок 300 с. `/token` принял `grant_type=device_code` и параметр `code` с секретом, ответил `authorization_pending`; без секрета — `invalid_client`. `invalid_grant` при опросе завершает ожидание истёкшего кода. Ошибки формата, отказа, ограничения и недоступности проверены на MockWebServer. Тест production-адресов ловит подмену authority. [Документация device flow](https://yandex.ru/dev/id/doc/ru/codes/screen-code-oauth). |
| Refresh, отзыв на этом ТВ, хранение DEVICE | Выполнено на тестах и сверке контракта | `yandexdisk/YandexDeviceOAuth.kt:96–129`, `yandexdisk/YandexDiskProvider.kt:26–36,45–49`, `objectstore/DeviceAuthSession.kt:89–118`, `tv/di/AppContainer.kt:142–145`. Срок локального refresh ограничен 90 сутками, сохраняется выданный новый refresh token. Живой запрос с заведомо недействительным refresh token дал `invalid_grant` при наличии секрета, без него — `invalid_client`. Отзыв использует access token устройства, vault и UUID находятся в разных файлах Keystore в `noBackupFilesDir`. [Refresh](https://yandex.ru/dev/id/doc/ru/tokens/refresh-client), [отзыв токена](https://www.yandex.ru/dev/id/doc/ru/tokens/token-invalidate). |
| `app:/`, upload href, листинг и скачивание | Выполнено на синтетическом Диске | `yandexdisk/YandexDiskStorage.kt:44–155,177–187`. До списка объектов дочитываются страницы `limit`/`offset`, отбираются имена Plasma TV, неполная выдача обнаруживается при несходящейся численности. PUT тела на выданный href идёт без OAuth, `202` требует появления файла. Для первого download href нужен OAuth, дальше при редиректе токен снимается. Хосты из примеров Яндекса входят в список. Использованы актуальные адреса документации после HTTP-перенаправления. [Папки приложений](https://yandex.ru/dev/yandex-360/disk/rest/ru/concepts/app-folders), [метаданные](https://yandex.ru/dev/yandex-360/disk/rest/ru/reference/meta), [загрузка](https://yandex.ru/dev/yandex-360/disk/rest/ru/reference/upload), [скачивание](https://yandex.ru/dev/yandex-360/disk/rest/ru/reference/content). |
| 429/503 и 403 | Частично | `objectstore/HttpRecovery.kt:39–68`, `yandexdisk/YandexDiskStorage.kt:132–136,189–200`. 429/503 проверены с заголовком и без него, 401 повторяется после refresh один раз. Диск документирует 403 при превышении объёма для запроса ссылки загрузки, но не фиксирует в этом описании соответствующее значение поля `error`. Тест отличает синтетический код нехватки места от общего 403. При продлении паузы параллельным ответом есть P2. [Ошибки загрузки](https://yandex.ru/dev/yandex-360/disk/rest/ru/reference/upload). |
| Изоляция маршрута, замена в обе стороны, offline и отмена | Выполнено на синтетическом Диске | `tv/di/AppContainer.kt:149–162`, `yandexdisk/YandexDiskProvider.kt:23–42`, `YandexDiskDatasetTest.kt` и `YandexDiskStorageTest.kt`. Раздельные ID `yandex`, `onedrive` и `google`. Тесты подтверждают получение после выключения отправителя, оба направления замены, независимое подтверждение очереди второго маршрута при 503 и отмену зависшего HTTP. Дифф `core/sync` пуст. |
| Секрет в конфигурации, отсутствие значений в Git и логах | Выполнено в проверенных границах | `app-tv/build.gradle.kts:91–121`, `yandexdisk/YandexDeviceOAuth.kt:35–60,63–104`. Значения из игнорируемого `local.properties` переданы в `git grep -q -F -f -` через stdin. Ноль совпадений Yandex ID, Yandex secret и Microsoft ID в дереве, базе, всех снимках коммитов `main..HEAD`, выводе Gradle и logcat PID приложения после появления кода. Пароль приложения присутствует в APK при заданной конфигурации, как описано в спецификации. |
| Сборка без ключей и фактическое отключение провайдера | Частично | `YandexDiskProvider.kt:23–34`, `DeviceAuthSession.kt:71–86,134–139`, `tv/data/sync/CloudSyncController.kt:59–73`. Чистый запуск без ключей показывает недоступную карточку, D-pad обходит её. Ранее сохранённый грант с тем же Client ID позволяет делать запросы в сборке без секрета (P1). |
| Совместимость Google Drive и OneDrive | Выполнено для исходного wire-формата и штатного обмена | `googledrive` не изменён относительно A31. `ObjectDataset.kt` не менялся, `DeviceAuthSession` добавил отдельный вызов только для Яндекса, OneDrive сохранил имена файлов `<имя>_<UUID>.json`. 19 Google и 27 OneDrive JVM-тестов, Android-проба Google и повторный экран OneDrive прошли. Новый дефект параллельной паузы затрагивает оба адаптера, использующие `HttpRecovery`. [Повторное ревью A31](REV-A31.md#повторное-ревью). |

## Находки

| Важность и вердикт | Место | Сценарий, результат и свидетельство | Критерий исправления |
| --- | --- | --- | --- |
| P1 · ПОДТВЕРЖДЕНО | `yandexdisk/YandexDiskProvider.kt:25–39`, `objectstore/DeviceAuthSession.kt:71–86,134–139`, `tv/data/sync/CloudSyncController.kt:59–73` | После входа установить APK с тем же Client ID и пустым секретом. Статус становится `CONFIGURATION_REQUIRED`, но `credentialId()` возвращает сохранённый ID, а действующий access token выдаётся без проверки конфигурации. Старт контроллера может восстановить маршрут и отправить запросы, хотя UI считает провайдер недоступным. В пробе с действующим сохранённым грантом `restore()` → `credentialId()` → `destination().inspect()` отправили 2 запроса вместо 0. | При неполной регистрации маршрут не должен возобновляться, а сохранённый access token не должен выдаваться для отправки. Проверить обновление поверх сохранённого гранта. |
| P2 · ПОДТВЕРЖДЕНО | `objectstore/HttpRecovery.kt:49–63`, `core/sync/.../RouteConnection.kt:65–79`, `core/sync/.../SyncRuntime.kt:119–127` | Два запроса одного провайдера уже начаты. Первый получает `Retry-After: 10` и засыпает, второй получает `Retry-After: 120` и продлевает общую паузу. Первый просыпается на 10-й секунде и повторяет запрос без повторной проверки deadline. Проба с общим `Throttle` и управляемым временем дала 2 отправки первой операции вместо 1. Один worker сериализует обычный обмен, но сравнение набора вызывает `destination.inspect()` вне его mutex. | Перед повтором сверять актуальную паузу после ожидания. При общем deadline 120 с повтор первого запроса на 10-й секунде отсутствует. |

Пробы временно добавлены в `YandexDiskStorageTest` и удалены после прогона. Для первой сохранить в `MemoryVault` grant с `expiresAtMs = Long.MAX_VALUE`, создать провайдер с тем же Client ID, пустым секретом и MockWebServer, восстановить и вызвать `inspect`, если выдан ID. Для второй задержать второй ответ на барьере до входа первой coroutine в `wait`, вернуть ему 429 на 120 с, продвинуть часы до 10 с и подсчитать отправки первой операции. Общая запись deadline достаточна для последовательного случая после отмены, но в этом сценарии она уже продлена к моменту отправки.

## Прогоны

2026-12-07, UTC. JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, OkHttp 5.5.1, Coroutines 1.11.0, SDK 37.0, adb 37.0.1, Emulator 37.2.13.

| Команда | Старт · код · время | Результат |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` с пустыми `PLASMA_YANDEX_CLIENT_ID`, `PLASMA_YANDEX_CLIENT_SECRET`, `PLASMA_ONEDRIVE_CLIENT_ID` | 14:51:44 · 0 · 105.15 с | 1018 JVM-тестов, 0 failures/errors, 5 live пропущены. Яндекс 25, OneDrive 27, Google Drive 19, core sync 36. Lint: 0 ошибок, 42 warnings, 1 hint. |
| Живые `POST https://oauth.yandex.ru/device/code` и `/token`, запросы с секретом и без него | 14:52:53 · 0 · 16.76 с | `device/code → 200`; device token без секрета → 400 `invalid_client`, с секретом → 400 `authorization_pending`; refresh с недействительным токеном без секрета → 400 `invalid_client`, с секретом → 400 `invalid_grant`. Записаны HTTP-коды, категории, адрес без параметров и интервалы. |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` с локальной конфигурацией | 14:53:51 · 0 · 15.93 с | Собраны APK приложения и инструментальных проб. |
| `emulator -avd tv34 -port 5620 -no-window -no-snapshot -no-audio -no-boot-anim` | 14:54:02, повтор 14:54:23 | Общий `tv34` уже работал на 5622. На 5620 запущена отдельная AVD с тем же именем, профилем Android TV x86 API 34 и чистыми данными в отдельном `ANDROID_AVD_HOME`. Первая попытка не смогла выделить 12 288 МБ для userdata, повтор с разделом 2 ГБ загрузился за 24.67 с. `adb shell` подтвердил API 34 и 1920×1080 при 320 dpi. |
| `adb -s emulator-5620 install -r`, `shell am start -W`, `shell input keyevent`, `exec-out screencap -p`, `logcat -d --pid` | Без ключей с 14:55:08, с ключами 14:55:47–14:56:05 · 0 | Онбординг: недоступная карточка без ключей, живой экран входа и возврат фокуса с ключами, crash-буфер пуст. OneDrive в той же сборке: живой экран с 14:56:21, возврат к карточке. |
| `./gradlew :providers:sync:yandex-disk:test --tests '*YandexDiskStorageTest.review*'` | 14:56:33 · 1 · 1.67 с | Две временные пробы упали на assertions по находкам: `expected:<0> but was:<2>` и `expected:<1> but was:<2>`. |
| `python3 tools/check-google-oauth.py --serial emulator-5620` | 14:56:49 · 0 · 11.30 с | `API34 OAuth flow/persist/restore: PASS`, `cloud exchange, replacement and offline writes: PASS`. HTTP синтетический, Keystore эмулятора реальный. |
| `./gradlew :providers:sync:google-drive:test :providers:sync:onedrive:test :providers:sync:yandex-disk:test` после восстановления | 14:56:49 · 0 · 1.07 с | 19/27/25, без падений. Восстановление исходников подтверждено Git. |
| `PLASMA_YANDEX_CLIENT_SECRET= ./gradlew :app-tv:assembleDebug` | 14:57:15 · 0 · 18.56 с | APK с Client ID и пустым секретом собран. |
| `adb -s emulator-5620 shell input keyevent`, `exec-out screencap -p`, `logcat -d --pid` в настройках | С ключами 15:00:05–15:00:14, без секрета 15:00:26–15:00:46 · 0 | С ключами показан живой экран и Back возвращает фокус на «Добавить провайдера». Без секрета на профиле без гранта OK по строке Яндекс Диска оставил панель и фокус на месте (0 отличающихся пикселей до и после). |
| `adb -s emulator-5620 emu kill`, `adb devices -l` | 15:00:46 · 0 | `OK: killing emulator`, в следующем списке 5620 отсутствует. |

## Мутации A32

Каждая отдельно, `./gradlew :providers:sync:yandex-disk:test`. Мутации исходного ревью OneDrive приведены в [REV-A31](REV-A31.md#повторное-ревью).

| Мутация | Код · время | Что упало |
| --- | --- | --- |
| Production authority с неверным базовым путём | 1 · 12.09 с | `productionAddressesAreYandexOAuthAndDisk` |
| Секрет исключён из формы | 1 · 10.30 с | `requestsFollowTheDocumentedForms` |
| Принудительно прочитать только первую страницу | 1 · 10.01 с | `listingPagesByOffsetAndOrdersByCreationTime`, `aListThatDoesNotAddUpIsNotAShorterList` |
| Передать токен в PUT на upload href | 1 · 5.40 с | 9 тестов, включая `objectsLiveInTheAppFolderAndMoveThroughLinks` и `secondTvReceivesDataAfterTheSenderIsGone` |
| Подтверждать 202 без проверки видимости | 1 · 9.74 с | `acceptedUploadCountsOnlyOnceTheFileIsVisible` |
| Игнорировать выданный новый refresh token | 1 · 9.44 с | `tokenIsRefreshedAfterThreeMonthsAndARevokedAccessAsksForSignIn` |

## Визуальная проверка

Сверено с [сеткой онбординга](../../design/design/screens/onb-2-sync.html), [панелью добавления](../../design/design/screens/settings-sync-add.html), [общим входом](../../design/design/screens/settings-sync-signin.html) и [дизайн-системой](../../design/18-design-system.md#8-12-синхронизация). Снимки уменьшены до 960×540.

- В онбординге вниз с Google Диска ведёт на Яндекс с ключами, без ключей — на Plasma Sync. Белая рамка одна. Длинная подпись «Свой сервер Plasma Sync» помещается, заголовки и текст выровнены в сетке, иконки облака и сервера соответствуют роли. [Без ключей](REV-A32/no-key-down.png), [после Back](REV-A32/keyed-back.png).
- Вход использует ту же панель и QR 174 dp в позиции x≈701, y≈111 dp. Структура и геометрия панели и QR укладываются в допуск 4 dp относительно общего макета. Видны адрес `ya.ru/device`, счётчик, сфокусированная «Отмена» и приглушённая подложка. Отдельный индикатор ожидания из макета отсутствует. Строка живого кода закрыта до записи кадра. Ошибки проверены на уровне транспорта и сессии, визуально снято ожидание подтверждения. [Онбординг](REV-A32/keyed-signin-masked.png), [настройки](REV-A32/settings-signin-masked.png).
- Панель добавления показывает одну выбранную секцию синхронизации и одну рамку действия. Подпись «Недоступно в этой сборке» переносится целиком, OK оставляет её в фокусе. Панель 320 dp против 340 dp в HTML, расхождение общего `OptionSheet` зафиксировано в A31. [Настройки без секрета](REV-A32/settings-no-secret.png).

## Отчёт автора

Сходятся итоги JVM, lint, реальный URL, обязательность секрета на обоих вариантах `/token` и синтетическая проверка Google. Утверждение об отключении при неполных ключах воспроизводится на профиле без гранта. JVM-проба восстановления ранее сохранённого гранта показала исключение P1. Мутации из этой проверки независимо подтверждают соответствующие тесты автора. [A32](../reports/A32.md), [исправления A31](../reports/A31.md#исправления-по-ревью).

## Открытое и непроверенное

- Живое согласие пользователя, получение access token, реальный refresh и отзыв, CRUD Диска с получением на втором ТВ, реальные коды ошибок 403/429 и подключённые панели остались непроверенными. Возвращённый `ya.ru/device` подтверждён и по HTTP, и на штатном экране приложения.
- Документирован статус 403 на переполненном Диске, формат конкретного значения `error` для этой ветви остаётся открытым вопросом. Дополнительная проверка нужна для конкурирующих изменений состава страниц одного каталога.
- Release, API 28 и замеры производительности по [27](../../27-ui-performance.md) вне прогона. Читаемость с дивана и физический ТВ → A02, не проверено.
- Прикладные файлы после мутаций и проб восстановлены. В коммит ревью входят отчёт A32, его снимки и дополнение к REV-A31.

## Повторное ревью

2026-12-07. Ветка автора влита fast-forward с `2677125` до `939339e`. Проверены исправления `e6eebd0` и `c8508bb`.

- **P1 закрыт.** Без регистрации `credentialId()` возвращает null, а уже известный ID не позволяет получить действующий токен. Грант остаётся в vault и подхватывается после возврата секрета. Тест контроллера проверяет, что маршрут не открывается. `DeviceAuthSession.kt:83–92`, `YandexDeviceOAuthTest.aGrantStoredByAConfiguredBuildStaysUnusedWithoutTheSecret`, `CloudProviderControllerTest.kt:86–93`.
- **P2 закрыт.** После ожидания и получения токена `HttpRecovery.kt:49–56` перечитывает паузу прямо перед отправкой. Тест `aPauseLengthenedByAnOverlappingRequestHoldsTheRepeat` в OneDrive и Яндекс Диске проверяет, что продление с 10 до 120 с предотвращает повтор на 10-й секунде.

`./gradlew test` с 15:12:09 (UTC) — код 0 за 63.14 с, включая загрузку и проверку SHA-256 закреплённого AAR `v0.1.8-plasma.1`.

Каждая мутация запущена отдельно через `./gradlew :providers:sync:yandex-disk:test` и тесты второго указанного модуля с `--continue`. Исходники восстановлены.

| Мутация | Код · время | Что упало |
| --- | --- | --- |
| Убрать проверку регистрации из `credentialId()` | 1 · 12.20 с | `aGrantStoredByAConfiguredBuildStaysUnusedWithoutTheSecret` и `unconfiguredBuildNeitherResumesNorHandsOutAStoredToken` в Google Drive |
| Разрешить выдачу сохранённого access token по уже известному ID без регистрации | 1 · 22.12 с | Те же тесты. Google Drive получил токен вместо ошибки конфигурации, Яндекс Диск отправил запрос и дождался тайм-аута MockWebServer |
| Убрать повторную проверку `Retry-After` перед отправкой | 1 · 11.93 с | `aPauseLengthenedByAnOverlappingRequestHoldsTheRepeat` в OneDrive и Яндекс Диске |

После восстановления `./gradlew test :providers:sync:yandex-disk:test --rerun :providers:sync:onedrive:test --rerun :providers:sync:google-drive:test --rerun` с 15:14:16 — код 0 за 13.38 с, 1024 теста, 0 failures/errors, 5 live пропущены. Эмулятор и живой обмен в повторном ревью не проверялись.

**Итог повторного ревью — merge.**
