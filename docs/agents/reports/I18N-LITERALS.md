# I18N-LITERALS — текст на языке профиля

Дата 2026-12-18. Ветка `i18n-literals`. Коммиты кода `8bbf0e89`, `bbb6ff03`, `eff52c90`.

## Приёмка

1. **Аудит.** Просмотрены строковые и символьные литералы в production-коде Android и JVM, XML-ресурсы, точки вывода ошибок и доступности, ответы LAN-пульта и их отображение в `remote-web`. Классификация ниже.
2. **Ресурсы.** Синхронизация, поиск серверов, настройки TorrServer и каталога, история, избранное, файлы и сопоставление серий используют `rememberProfileText`. В обеих локалях совпадают 307 добавленных идентификаторов и типы аргументов форматирования. Для чисел использованы plurals, для дат и длительности — локаль профиля. Сообщения аудио теперь форматируются при показе панели. Кнопка открытия клавиатуры получает подпись для TalkBack из ресурсов профиля.
3. **Причины.** [AutoPick.kt](../../../core/model/src/main/kotlin/app/plasmatv/core/model/source/AutoPick.kt) передаёт сезон, серию, отключение HDR, форматы и число сидов вместе с существующим кодом и доступными разрешениями. [WatchPick.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/WatchPick.kt) форматирует отказ на ТВ. Старая строка осталась запасной. Ошибки поискового запроса и проверки TorrServer хранят причину для повторного форматирования при показе.
4. **Копирайт.** Названия в EN — Google Drive, OneDrive и Yandex Disk. В листе добавления провайдера «Подключён» стоит под названием, чтобы справа от длинных названий оставалось место для шеврона.
5. **Защита.** [Проверка](../../../tools/check-i18n-literals.py) проверяет Kotlin в `app-tv/src/main`, включая сырые строки, вложенные шаблоны, символы и Unicode-экранирование. Для оставшихся исключений закреплено точное множество литералов каждого разрешённого файла. Повторный литерал меняет контрольную сумму. Команда добавлена в [§7 промпта исполнителя](../prompts/executor.md#7-пограничные-кейсы-из-практики).

## Аудит

| Класс | Места и результат |
| --- | --- |
| Исправлено | `SyncSettings`, `CloudService`, `SyncSwitchPrompt`. Списки, статус, вход, выход, отключение, ошибки и название хранилища берутся из ресурсов. Переиспользованы уже переведённые строки авторизации и ошибок облака. |
| Исправлено | `SettingsScreen`, `SearchServersSection`, `TorrServerParams`. Параметры, результаты проверки, единицы измерения, формы, подтверждения, сообщения о сохранении и отладочная карточка рекомендаций. |
| Исправлено | `HistoryScreen`, `FavoritesScreen`, `FavoritesModel`, `TorrentFilesScreen`, `EpisodeMappingPanel`, `EpisodePlan`, `EpisodeTags`. Названия фильтров, сортировка, даты, количества, пустые состояния, единицы, причины непризнанного файла и ошибки привязки. |
| Исправлено | `PlasmaShell`, `ProfileScreen`, `States`, `PlaybackScreen`, `AudioTrackStatus`, `SearchField` в `:ui:design`. Тосты, ошибка избранного, имя в PIN-диалоге, загрузка, буфер, аудиостатус, действие TalkBack. |
| Исправлено | `AutoPick`, `WatchPick`, `SourcesScreen`: причины отказа и строка найденной раздачи. `RemoteBackendImpl`: когда каталог недоступен и сохранённого названия нет, тип медиа форматируется по языку профиля. |
| Уже локализовано | `UserMessages` использует ru/en и заново форматирует ошибку для экрана. `PlaybackFailure`, `PlayerPreparing`, `TrackRules` получают `UiText` в UI, их русские умолчания сохранены для старых вызовов без него и юнит-тестов. `:ui:design` `NavRail`, `DescriptionBlock`, `WatchWords` выбирают ru/en по `LocalUiLanguage`. |
| Уже локализовано | Метаданные настройки в `SettingsRepository` и `RemoteSettingsHandler` отправляют обе локали. Пульт показывает ошибки по коду, выбирает собственный язык для словаря `remote-web/src/i18n.ts`, русские строки `format`, `mine/logic`, `pair/logic`, `ProfileEditor` имеют английскую ветку. Категории и поджанры TMDB имеют ru/en в `TmdbCatalogProvider` и `TmdbSubgenres`. |
| Внутреннее | `EpisodeTags`, `TorrentSelection`, `ExternalSubtitles`, `ReleasePresentation`, `TitleAttributes`, `IntroSkip`, `CrewRole`, `SearchViewModel` распознают имена файлов, язык, озвучку, роли, раскладку. Типы озвучки преобразуются на ТВ через ресурсы. `CatalogViewModels` хранит запасные заголовки технических рядов, экран выводит ресурсы по ID. `FrameRateOutput` содержит диагностический лог. Сетевые исключения движков, поиска и каталога отображаются через перевод их кодов. `:remote:server` передаёт коды ошибок протокола. Тесты и веб-моки исключены из production-аудита. |
| Намеренно | Google Диск и Яндекс Диск в RU, английские названия в EN. `Русский` и `English` в выборе языка — самоназвания. Имя «Профиль 1» у перенесённой записи — сохранённое имя пользователя. Названия собственных серверов, фильмов, эпизодов и дорожек приходят из данных; перевод статических подписей их не заменяет. |

## Прогоны

| Команда | Результат |
| --- | --- |
| `./gradlew --no-daemon test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest :app-tv:lintDebug` | 0, 86,15 с на `eff52c90`. `BUILD SUCCESSFUL in 1m 25s`, 255 задач. В XML 2036 тестов, 0 ошибок, 5 пропусков. `generateLicenseNotices UP-TO-DATE`, ошибка POM не возникла. |
| `pnpm --dir remote-web test` | 0, 12,17 с на финальном повторе. Vitest — 31 файл, 412 тестов прошли. |
| `python3 tools/check-i18n-literals.py` | Исходный запуск — 1, 632 найденных вхождения. После правок — 0. Временные мутации: русский комментарий — 0; обычный литерал, вложенный шаблон, сырая строка и `\u042f` — каждый код 1. Мутации удалены. |
| `python3 tools/check-privacy.py` | 0, 5,85 с. `privacy: 0 hits` после индексирования кода и отчёта со снимками. |
| `git diff --check`; `python3 docs/agents/check-links.py docs/agents/prompts/executor.md docs/agents/reports/I18N-LITERALS.md` | 0, 0,02 с для ссылок. |

До финального прогона исправлены дубли имён ресурсов, smart cast полей из другого модуля и обращение к ресурсам через `LocalContext` в отладочном хосте. Обновлено ожидание теста Plasma Sync до фактической строки из ресурса. Промежуточное замечание lint об отступе во время редактирования файла не повторилось на зафиксированном коммите.

## Эмулятор tv34

AVD запущен с `-read-only -no-window -no-snapshot -no-audio -port 5580`. Только `adb -s emulator-5580`. Разрешение 1920×1080, плотность 320. Английский профиль выбран в онбординге, сравнение с RU через отладочную локаль. Подключённые провайдеры на экране — подставные состояния `gd:ok,plasma:ok`. QR-код и обмен смоделированы штатными инструментальными пробами. Реальные облачные аккаунты и физические ТВ не использовались.

Снимки через `adb -s emulator-5580 exec-out screencap -p` и UI Automation. Названия Google Диск, Google Drive, OneDrive, Яндекс Диск, Yandex Disk и Plasma Sync целиком видны на обоих снимках. Положение рамки фокуса проверено при переходах D-pad по меню и при открытии диалогов.

Самые длинные тестовые названия в шапке списка серий — «The Adventures of the Last Lighthouse Keeper» и «Приключения последнего смотрителя маяка». Они помещаются вместе с числом сезонов. Русские названия и описания эпизодов в английском снимке — данные подставного каталога.

| Сценарий | Снимки |
| --- | --- |
| Добавление провайдера | [EN](I18N-LITERALS/add-provider-en.png) · [RU](I18N-LITERALS/add-provider-ru.png) |
| Вход по коду и выбор данных с подставным провайдером | [Вход EN](I18N-LITERALS/sign-in-en.png) · [RU](I18N-LITERALS/sign-in-ru.png) · [Выбор EN](I18N-LITERALS/sync-choice-en.png) · [RU](I18N-LITERALS/sync-choice-ru.png) |
| Синхронизация, Plasma Sync, отключение и выход | [Синхронизация EN](I18N-LITERALS/sync-en.png) · [RU](I18N-LITERALS/sync-ru.png) · [Plasma Sync EN](I18N-LITERALS/plasma-en.png) · [Отключение EN](I18N-LITERALS/disconnect-en.png) · [RU](I18N-LITERALS/disconnect-ru.png) · [Выход EN](I18N-LITERALS/sign-out-en.png) · [RU](I18N-LITERALS/sign-out-ru.png) |
| Настройки поиска и форма добавления | [EN](I18N-LITERALS/search-servers-en.png) · [RU](I18N-LITERALS/search-servers-ru.png) · [Форма EN](I18N-LITERALS/search-add-en.png) |
| Параметры и подтверждение сброса TorrServer | [Кеш EN](I18N-LITERALS/torr-cache-top-en-US.png) · [RU](I18N-LITERALS/torr-cache-top-ru-RU.png) · [Сброс EN](I18N-LITERALS/torr-reset-dialog-en-US.png) · [RU](I18N-LITERALS/torr-reset-dialog-ru-RU.png) |
| История и избранное, пустой профиль | [История EN](I18N-LITERALS/history-en.png) · [RU](I18N-LITERALS/history-ru.png) · [Избранное EN](I18N-LITERALS/favorites-en.png) · [RU](I18N-LITERALS/favorites-ru.png) |
| Файлы и сопоставление серий | [Файлы EN](I18N-LITERALS/files-en.png) · [RU](I18N-LITERALS/files-ru.png) · [Нераспознанные EN](I18N-LITERALS/files-unknown-en.png) · [Сопоставление EN](I18N-LITERALS/mapping-en.png) · [RU](I18N-LITERALS/mapping-ru.png) |
| Отказ автовыбора при 50 сидах и требуемых 100 | [EN](I18N-LITERALS/autopick-en-US.png) · [RU](I18N-LITERALS/autopick-ru-RU.png) |

Макет сравнения для листа добавления отрендерен через `/opt/google/chrome/google-chrome --headless --window-size=1920,1080 --screenshot=/tmp/plasma-i18n-mock-add.png`. Панель приложения имеет ширину 320 dp, макет — 340 dp. Это расхождение превышает ±4 dp. В рамках задачи сохранена ширина общего компонента и скорректировано расположение статуса в строке. [Макет добавления](../../design/design/screens/settings-sync-add.html)

Фокус и отображаемый текст проверены через дерево доступности. Озвучивание физическим TalkBack и читаемость с дивана → A02, не проверено. История и избранное с заполненной медиатекой на эмуляторе не проходились. Успешный обмен с внешними облаками в приёмку не входил.

Инструментальные команды выполнялись как `adb -s emulator-5580 shell am instrument -w <аргументы> app.plasmatv.tv.debug.test/<класс>`.

| Проба и аргументы | Результат |
| --- | --- |
| `app.plasmatv.tv.ui.sync.CloudSignInUiProbe` | 0, 19,09 с, `CloudSignInUiProbe PASS`. |
| `app.plasmatv.tv.ui.details.AutoPickQualityProbe`, `-e mode failure -e language en-US\|ru-RU` | 0, 5,07 и 4,92 с. Оба `INSTRUMENTATION_CODE: -1`, текст включает лимит 100 сидов. |
| `app.plasmatv.tv.playback.UiProbe`, `-e screen multi-files -e unknown true -e language en-US\|ru-RU` | На повторе EN и финальном RU код 0, `ui probe done`, 7,80 и 18,14 с. Первый длинный EN-прогон вернул `INSTRUMENTATION_CODE: 0` при перезапуске между локалями. Скриншоты EN сняты до перезапуска. |
| `app.plasmatv.tv.ui.settings.TorrServerParamsFocusProbe`, `-e mode shots -e holdMs 2500 -e language en-US\|ru-RU` | 0, 36,93 и 36,02 с, оба `INSTRUMENTATION_CODE: -1`. Первый RU-прогон ожидал старое название пункта «Торрент-движок». Повтор после обновления проверки дошёл до диалога сброса. |

## Инструменты и изменённые файлы

JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Media3 1.11.1, Android Emulator 37.2.13.0, adb 37.0.1, Node 24.15.0, pnpm 12.5.1. Изменения в `app-tv`, `core/model`, `ui/design`, `tools/check-i18n-literals.py` и промпте исполнителя. Полный список показывает `git show --stat 8bbf0e89`.
