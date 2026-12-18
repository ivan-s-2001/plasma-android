# REV-A31 — OneDrive и общий объектный провайдер

**Вердикт: merge после правок.** Тесты пропускают подмену OAuth authority, короткая пауза Graph теряется при отмене запроса, а посторонний JSON в подпапке Plasma TV попадает в список объектов синхронизации.

Ревью от 2026-12-07. База `main` (`88bda25`), проверенная вершина `contributor/onedrive-sync-provider` — `45c473d`. Отдельного файла задачи A31 и предыдущего ревью этой ветки в репозитории нет. Критерии взяты из поручения REV-A31, строки A31 в [дорожной карте](../../10-roadmap.md), [API провайдеров](../../28-sync-provider-api.md) и [спецификации OneDrive](../../33-onedrive-oauth.md). Дифф ядра пуст.

## Критерии приёмки

В таблицах `onedrive/`, `objectstore/`, `googledrive/` — пакеты одноимённых провайдеров в `providers/sync/`, `tv/` — пакет приложения `app.plasmatv.tv`.

| Пункт | Результат | Свидетельства |
| --- | --- | --- |
| Существующий Google Drive: грант, wire-формат и курсоры | Выполнено на проверенных границах | `googledrive/GoogleTokenVault.kt:8–22` сохраняет поля JSON, номер формата и обработку v1. Файл `sync-google-grant.enc`, тип `google-drive`, ID `google`, ключ связи `sync.google-link.v3` сохранены (`tv/di/AppContainer.kt:137–153`, `googledrive/GoogleDriveProvider.kt:13–26`, `tv/data/sync/RoomProviderLinks.kt:9–12`). У `Head` и `Version` прежние поля, JSON v2 без дискриминатора типа, прежние namespaces, порядок ленты и подтверждение receipt после записи (`objectstore/ObjectDataset.kt:20–27,58–74,94–126`). Пагинация Google `nextPageToken` и параметры multipart прежние (`googledrive/GoogleDrive.kt:82–134`). Валидатор ID блока расширен до 200 символов и `!`, прежний диапазон входит в новый. 19 JVM-тестов Google и проба flow/persist/restore/exchange на API 34 прошли. |
| Device flow и refresh | Частично | `onedrive/MicrosoftDeviceOAuth.kt:57–125`, `objectstore/DeviceAuthSession.kt:28–68,89–102`. Опрос учитывает `authorization_pending` и `slow_down`, завершает отказ и истечение кода, `invalid_client` переводит в ошибку конфигурации. `bad_verification_code` завершает с `INVALID_RESPONSE`. `/common` подходит личным и рабочим аккаунтам, `/consumers` — только личным. Запрошены `Files.ReadWrite.AppFolder User.Read offline_access`; refresh заменяет выданный заново refresh token, `invalid_grant` требует вход. На ТВ получен живой код, обработка ответов и ротация проверены на MockWebServer. Выбор production authority не покрыт тестами (P1). [Microsoft Device Flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code), [Microsoft refresh](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow#refresh-the-access-token), [RFC 8628](https://www.rfc-editor.org/rfc/rfc8628.html#section-3.5). |
| `approot`, `!` в ID, пагинация, 429/503 | Частично | `onedrive/OneDriveStorage.kt:59–149,151–190`. Запросы по пути внутри special folder и скачивание по ID соответствуют схеме адресации Graph. Относительный путь собран посегментно, ID блока допускает `!`, абсолютный `nextLink` передаётся целиком с проверками источника и цикла, у preauth-загрузки свой запрос без Bearer. Ответы 429/503 проверены с секундами и HTTP-датой. Отмена короткой паузы и отбор файлов дают два дефекта P2. [App folder](https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder), [адресация](https://learn.microsoft.com/en-us/graph/onedrive-addressing-driveitems), [пагинация](https://learn.microsoft.com/en-us/graph/paging), [throttling](https://learn.microsoft.com/en-us/graph/throttling). |
| Второй маршрут, отдельное подтверждение, обе стороны замены, offline и отмена | Выполнено на синтетическом Graph | `tv/di/AppContainer.kt:149–161` регистрирует отдельный тип рядом с Google, `onedrive/OneDriveProvider.kt:16–34` использует ID `onedrive`; ядро связывает очередь по ID (`core/sync/.../SyncRuntime.kt:110–115`). `OneDriveDatasetTest.kt:41–100` проверяет получение без отправителя, выбор обоих направлений и отдельную очередь при 503. `OneDriveStorageTest.kt:187–195` подтверждает отмену зависшего PUT. |
| DEVICE и проверка Client ID | Выполнено в границах прогона | `tv/di/AppContainer.kt:139–140`, `tv/data/sync/AndroidCredentialFile.kt:14–42`, `onedrive/OneDriveTokenVault.kt:9–21`. Keystore и `noBackupFilesDir`; в ядро передаётся ID учётных данных, OAuth grant остаётся в vault. `git grep -q -F -f -` с Client ID из игнорируемого `local.properties` ветки автора дал 0 совпадений в tracked tree, базе и снимках всех коммитов `main..HEAD`. Значение подано через stdin. В logcat PID приложения после показа кода совпадений Client ID, `device_code`, `refresh_token`, `Bearer` нет. |
| Сборка без Client ID, настройки и онбординг | Выполнено для неподключённого OneDrive | `app-tv/build.gradle.kts:91–116`, `tv/ui/settings/SyncSettings.kt:262–269,294–297`, `tv/ui/profile/OnboardingSync.kt:178–210,230–233`. Без ID APK собирается, OneDrive помечен недоступным в обоих местах. С ID вход открыт через D-pad на `tv34`, Back вернул фокус. Подключённые экраны OneDrive остались за живой авторизацией. |

## Находки

| Важность и вердикт | Место | Сценарий и результат | Свидетельство и критерий исправления |
| --- | --- | --- | --- |
| P1 · ПОДТВЕРЖДЕНО · покрытие | `onedrive/MicrosoftDeviceOAuth.kt:28,122`, `OneDriveProvider.kt:13,19`, `MicrosoftDeviceOAuthTest.kt:28–48` | Если заменить production `/common` на `/organizations`, личный аккаунт перестанет поддерживаться. Все 24 теста остаются зелёными, хотя тест проверяет наличие `/common` на проводе. | Тест подставляет собственный URL уже с `/common`, поэтому проверяет путь из фикстуры. Мутация прошла с кодом 0. Тест должен падать при подмене authority, который реально выбирает конструктор. [Типы tenant для Device Flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code#device-authorization-request). |
| P2 · ПОДТВЕРЖДЕНО | `onedrive/OneDriveStorage.kt:157–174`, `tv/ui/settings/SyncSettings.kt:147–153,203–205` | Сравнение наборов получает 429 с `Retry-After: 10`. Пользователь отменяет сравнение и запускает его снова до истечения 10 с. Второй Graph-запрос уходит сразу. | Задержка текущей coroutine защищает обычный повтор, а общий deadline записывается только при длинной паузе или исчерпании повторов. В пробе с одним `Throttle`, остановкой первого `prepare()` внутри `wait` и вторым `prepare()` при том же времени счётчик запросов сразу стал 2 при ожидаемом 1. Повторное обращение должно соблюдать выданную паузу после отмены, без удержания отменённого UI. |
| P2 · ПОДТВЕРЖДЕНО | `onedrive/OneDriveStorage.kt:91–96,124–129`, `objectstore/ObjectDataset.kt:37–43,131–139` | Пользователь помещает `notes.json` в `plasma-dataset-v2`. Файл с обычным валидным Graph ID включается в список manifests, затем чтение набора пытается разобрать его как `Head`. | Расширение отделяет фотографии, а facet — папки. Имя создаваемого объекта имеет суффикс UUID, которого проверка списка не требует. В пробе MockWebServer лишний `notes.json` с телом `{}` вернулся вместе с валидным объектом: ожидался один ID, получено два. Чужие файлы с именами вне формата Plasma TV должны исключаться, а ошибки настоящих объектов должны оставаться явными. |

## Прогоны

Все времена 2026-12-07, UTC. JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, OkHttp 5.5.1, Coroutines 1.11.0, SDK 37.0, Emulator 37.2.13, adb 37.0.1.

| Команда | Старт · код · время | Результат |
| --- | --- | --- |
| `PLASMA_ONEDRIVE_CLIENT_ID= ./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 14:31:06 · 0 · 160.44 с | `BUILD SUCCESSFUL in 2m 40s`. 990 тестов, 0 failures/errors, 5 live пропущены. Из них OneDrive 24, Google Drive 19, core sync 36, app-tv 596. Lint: 0 ошибок, 42 warnings, 1 hint. |
| `./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest` с Client ID через окружение | 14:33:52 · 0 · 8.38 с | Собраны debug и androidTest APK для пробы. |
| `adb devices -l`, `emulator -list-avds`, `emulator -avd tv34 -port 5620 -no-window -read-only -no-snapshot-load -no-snapshot-save` | 14:31 · ADB и список AVD 0 | Перед запуском список устройств пуст, порт свободен. Старт API 34, `sys.boot_completed=1`. adb предупреждает о порте 5621 вне рекомендованного диапазона, команды на `emulator-5620` отработали. |
| `adb -s emulator-5620 install -r`, `shell am start -W`, `shell input keyevent`, `exec-out screencap -p`, `logcat -d --pid` | Прогон с ID 14:34:29–14:34:46 · 0 · 17 с | Оба APK установлены. Вход через реальный Microsoft devicecode, ожидание, Back. Код закрыт на потоке изображения до записи файла. Crash-буфер пуст. |
| `python3 tools/check-google-oauth.py --serial emulator-5620` | 14:35:14 · 0 · 10.88 с | `API34 OAuth flow/persist/restore: PASS`, `cloud exchange, replacement and offline writes: PASS`. Синтетический HTTP и реальный Keystore эмулятора. |
| `./gradlew :providers:sync:onedrive:test --tests '*OneDriveStorageTest.review*'` | 14:35:57 · 1 · 2.96 с | Две временные пробы из таблицы упали на утверждениях о результате, обе удалены после прогона. Рецепты ниже. |
| `PLASMA_ONEDRIVE_CLIENT_ID= ./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` после восстановления | 14:36:26 · 0 · 2.38 с | `BUILD SUCCESSFUL in 2s`, повторное считывание XML: 990, 0 failures/errors, 5 skipped. Gradle использовал кеш. |
| `./gradlew :providers:sync:google-drive:test --rerun` | 14:40:54 · 0 · 7.22 с | Отдельный принудительный прогон 19 тестов Google Drive. |
| `adb -s emulator-5620 shell input keyevent`, `exec-out screencap -p`, `logcat -d --pid` в настройках с ID | 14:41:33–14:41:43 · 0 · 10 с | OK на OneDrive открыл живой QR и таймер, Back вернул фокус на «Добавить провайдера». Совпадений в logcat нет, crash-буфер пуст. |
| `adb -s emulator-5620 emu kill`, `adb devices -l` | 14:41:58 · 0 | `OK: killing emulator`, следующая проверка списка подтвердила отсутствие 5620. |

Воспроизведение проб в `OneDriveStorageTest` с его `graph`:

- Для паузы создать `OneDriveStorage` с `f.throttle` и `wait`, который завершает `CompletableDeferred<Unit>` и вызывает `awaitCancellation()`. Настроить `f.graph.intercept` на 429 с `Retry-After: 10`. Запустить `prepare()` в дочерней coroutine, дождаться сигнала о входе в `wait` и вызвать `cancelAndJoin()`. Снять перехват, повторить `prepare()` с тем же временем `f.now = 0`. Вывод: `Graph requests in the first 10 seconds expected:<1> but was:<2>`.
- Для JSON загрузить один объект вызовом `f.objects.put("generation", byteArrayOf(1))`. Добавить в `f.graph.folders.getValue("plasma-test")` объект `FakeGraph.Item("FOREIGN!1", "notes.json", Instant.EPOCH, "{}".toByteArray())`. Проверить, что `f.objects.list()` содержит только ID загрузки. Вывод: `expected:<[F04AA961744A809C!1]> but was:<[FOREIGN!1, F04AA961744A809C!1]>`.

## Мутации

С 14:34:50, по одной, каждый раз `./gradlew :providers:sync:onedrive:test`. Исходники восстановлены из сохранённых копий, итог проверен Git.

| Мутация | Код · время | Тесты |
| --- | --- | --- |
| OAuth authority `/common` → `/organizations` | 0 · 8.56 с | **ВЫЖИЛА**, 24 теста прошли |
| `slow_down` не увеличивает интервал | 1 · 7.85 с | `sessionPacesPollingThenStoresTheGrantWithoutExposingIt` |
| Refresh сохраняет старый refresh token при ротации | 1 · 7.73 с | `refreshRotatesTheStoredTokenAndARevokedConsentAsksForSignIn` |
| Парсер ищет `@ignored` вместо `@odata.nextLink` | 1 · 7.81 с | `foreignOrRepeatingNextLinksAndForeignFilesAreNotTrusted`, `listingFollowsEveryNextLinkAndOrdersByCreationTime`, `emptyIsConfirmedOnlyByAMissingFolderWhileTheAppFolderAnswers` |
| Длинная пауза устанавливается на 0 мс | 1 · 7.83 с | `httpDateRetryAfterAndMissingHeader`, `longRetryAfterStopsAllRequestsUntilItEnds` |
| Regex ID объекта отвергает `!` | 1 · 3.86 с | 8 упали, среди них `secondTvReceivesDataAfterTheSenderIsGone`, `bothSidesWithDataAskAndEitherAnswerReplacesTheOther`, `objectsLiveInTheAppFolderAndAreNeverOverwritten` |

## Визуальная проверка

`tv34`, 1920×1080 при 320 dpi. Приложенные кадры уменьшены до 960×540. Сверены со структурой HTML-макетов [онбординга](../../design/design/screens/onb-2-sync.html), [добавления](../../design/design/screens/settings-sync-add.html) и [входа](../../design/design/screens/settings-sync-signin.html), а вход также с [визуальным сравнением автора](../reports/A31/signin-mockup-vs-tv34-masked.png).

- Онбординг сохраняет сетку 2×2. С ID вправо с Google Диска выделяется OneDrive, OK открывает вход, Back возвращает одну активную рамку на OneDrive. Без ID вправо с Google Диска переходит на Plasma Sync. Самая длинная подпись «Свой сервер Plasma Sync» помещается. Нейтральные облака и сервер соответствуют ДС. [Без ID](REV-A31/no-key-onboarding.png), [после Back](REV-A31/keyed-back.png).
- В настройках одна выбранная секция «Синхронизация» и активная рамка в панели. Метка «Недоступно в этой сборке» переносится на две строки целиком. Строка OneDrive принимает фокус, OK сохраняет открытую панель и фокус на строке. Секции и иконки соответствуют макету. Фактическая ширина панели 320 dp при 340 dp в HTML, разница 20 dp возникает в общем `OptionSheet`. [Панель без ID](REV-A31/no-key-settings-down.png).
- Вход: панель начинается около x=628 dp, QR около x=701, y=111 dp, размер 174 dp. Эти геометрические параметры совпадают с макетом в пределах 4 dp. Полос прокрутки и обрезки нет. В общей панели есть отдельная подпись коду, строка ожидания переносится, индикатор ожидания из HTML отсутствует. На обоих снимках строка живого кода закрыта. «Отмена» видна и сфокусирована. Состояния ошибок осмотрены по ветвям UI и проверены на уровне OAuth/session, кадры ошибок и подключённого состояния не снимались. [Вход в онбординге](REV-A31/keyed-signin-masked.png), [вход в настройках](REV-A31/keyed-settings-signin-masked.png), [настройки после Back](REV-A31/keyed-settings-back.png).

## Отчёт автора

- Число тестов, итог lint, синтетические пробы Google, доступность сборки без ID и запрос живого кода воспроизошли. Lint также вывел 1 hint. В независимых мутациях подтверждены проверки пагинации, долгой паузы и `!`; мутация production authority добавляет обнаруженный пробел в покрытии. [A31](../reports/A31.md).
- Формулировка «поведение Google не менялось» подтверждается для существующего wire v2, гранта, привязки и обмена. В обобщённом валидаторе расширился допустимый диапазон ID блока, включая длину с 100 до 200. Ранее валидные файлы по-прежнему принимаются.

## Вопросы и границы

- Microsoft Learn описывает App Folder для личных и рабочих аккаунтов, а таблица разрешений `Get special folder` указывает `Files.ReadWrite.AppFolder` как минимальное разрешение для личного аккаунта и `Files.Read` для рабочего. Пока живой CRUD не пройден, совместимость рабочего аккаунта остаётся открытой. [App Folder](https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder), [Get special folder](https://learn.microsoft.com/en-us/graph/api/drive-get-specialfolder).
- Запись о регистрации Entra от 2026-12-07 из `docs/33-onedrive-oauth.md:12` в [реестре решений](../../11-decisions.md) отсутствует. Пульт телефона предлагает вход только в Google Drive, этот сценарий обозначен открытым вопросом спецификации.
- Живой вход с согласием, обмен между двумя аккаунтными устройствами, ротация и отзыв на Microsoft, живое обновление поверх уже подключённого Google Drive, подключённые панели OneDrive, API 28, release и замеры производительности по [27](../../27-ui-performance.md) не проверены. Читаемость с дивана и физический ТВ → A02, не проверено.
- Изменённые файлы ревью — этот отчёт и безопасные снимки рядом. Прикладные изменения для мутаций и пробы возвращены к `45c473d`.

## Повторное ревью

**Вердикт A31: merge по трём исходным находкам.** Проверено 2026-12-07 после fast-forward ветки ревью до `1841225`. Все три исходные находки закрыты коммитом `48d8c2e`. При совместном слиянии с A32 остаётся новый P2 общего обработчика HTTP при пересекающихся запросах. [REV-A32](REV-A32.md#находки).

| Исходная находка | Результат повторной проверки |
| --- | --- |
| P1 · production authority | Закрыта. `OneDriveEndpointsTest.kt:15–40` собирает реальный провайдер с обычными настройками и наблюдает URL через interceptor. Мутация `/common` → `/organizations`, которая прежде выживала, теперь убивается тестом. |
| P2 · отмена короткой паузы | Закрыта для исходного случая. `objectstore/HttpRecovery.kt:49–63` сохраняет паузу до ожидания. `OneDriveStorageTest.cancelledShortPauseStillHoldsTheNextRequest` отменяет первый вызов и проверяет задержку следующего. Возврат старого поведения ломает тест. |
| P2 · посторонний JSON | Закрыта. `onedrive/OneDriveStorage.kt` отбирает файлы по `objectstore/ObjectFiles.kt:9–13`. Регулярное выражение соответствует формату загрузок до исправления. `OneDriveStorageTest.aJsonTheUserDroppedIntoTheFolderIsNotAnObject` проверяет `notes.json` в каталоге с объектом набора. |

`./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — код 0, 105.15 с, 1018 тестов, включая 27 OneDrive и 19 Google Drive, 5 live пропущены. Отдельный прогон трёх облачных провайдеров после восстановления исходников — код 0, 1.07 с. На изолированном `tv34` (5620) из онбординга финальной APK показаны QR и таймер OneDrive, Back вернул фокус на карточку. Google OAuth flow/persist/restore и обмен на синтетическом HTTP прошли за 11.30 с. Эмулятор остановлен. Вход с согласием и живой обмен OneDrive не проверялись. [Воспроизводимые команды и ограничения](REV-A32.md#прогоны).

Каждая мутация запущена отдельно через `./gradlew :providers:sync:onedrive:test`, исходники после неё восстановлены:

| Мутация | Код · время | Тесты |
| --- | --- | --- |
| Production `/common` → `/organizations` | 1 · 8.65 с | `productionSignInUsesTheCommonAuthorityAndDataUsesGraph` |
| `slow_down` не повышает интервал | 1 · 8.64 с | `sessionPacesPollingThenStoresTheGrantWithoutExposingIt` |
| Игнорировать новый refresh token | 1 · 9.16 с | `refreshRotatesTheStoredTokenAndARevokedConsentAsksForSignIn` |
| Игнорировать `@odata.nextLink` | 1 · 9.54 с | 4, включая `listingFollowsEveryNextLinkAndOrdersByCreationTime` |
| Пауза записывается на 0 мс | 1 · 9.08 с | 4, включая `longRetryAfterStopsAllRequestsUntilItEnds` |
| Отклонять `!` в ID | 1 · 5.15 с | 9, включая `secondTvReceivesDataAfterTheSenderIsGone` |
| Запоминать только длинную паузу | 1 · 9.39 с | `cancelledShortPauseStillHoldsTheNextRequest` |
| Принимать любой `.json` | 1 · 7.94 с | `aJsonTheUserDroppedIntoTheFolderIsNotAnObject` |
