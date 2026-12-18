# A58-POLISH: главная и карточка — языки и макеты

> **Цель:** отчёт задачи A58-POLISH (переводы через язык профиля, расхождения главной с макетами).
> **Статус:** выполнено, кроме перечисленного в «Не сделано»
> **Обновлено:** 2026-12-14 · **Основание:** [A58](A58.md), раздел «Эмулятор» и A58-MERGE
> **Связанные:** [дизайн-система](../../design/18-design-system.md), [профили](../../30-profiles.md)

Ветка `contributor/tern`, коммиты `8aeb59d3`, `ace37f98`, `c136924e`, `f13032c8`, затем tokens.css и ДС.

## Пункт 1. Язык профиля

- **Статус просмотра** (`8aeb59d3`). `WatchWords` в `:ui:design` (`Watch.kt`): `ru-RU` / `en-US`, любой другой язык — русский, как в `NavRail`. `watchStatusText(state, wide, words)`, `remainingWords`, новый `remainingDuration`, `EpisodeNumber.short(words)`; `WatchStatusLine`, `WatchBadge`, `NewEpisodeCard`, `MediaArtworkCard` берут слова из `LocalUiLanguage`. Главная передаёт слова в `watchStatusText`. Вызовы без параметра работают как раньше (русский). Тест `WatchStatusLanguageTest`: в английском нет кириллицы во всех видах статуса, точные английские строки, неизвестный язык = русский.
- **Тексты ошибок** (`ace37f98`). `UserMessage` хранит `cause`, `stale`, `server`; `Throwable.toUserMessage(language)` даёт русский и английский текст всех ошибок (каталог, поиск раздач, встроенный движок, TorrServer); `UserMessage.localized(language)` переписывает сообщение на язык профиля **при показе**, поэтому VM не знают язык, а смена языка действует сразу. `HomeScreen`, `ErrorView` (заголовок, «Повторить», «Настройки», «Нужна настройка») и ошибки в `BrowseScreens` показывают `localized(...)`. Заголовки рядов приложения («Продолжить просмотр», «Рекомендуем вам», «Каталог») — из строк профиля (`rowTitle`); в английском профиле раньше были русскими. Тесты: `UserMessagesLanguageTest` (все ошибки без кириллицы, русский по умолчанию, перевод устаревшего и именованного TorrServer), `HomeUiLanguageTest` (сообщения и заголовки рядов не выводятся как есть).
- **Карточка фильма/сериала** (`c136924e`). `DetailsScreen`, `DetailsDescription`, `EpisodeLabels`: кнопки, подписи, «Серии», «Актёры и съёмочная группа», «Коллекция TMDB», «Вы здесь», тосты, «Описание пока отсутствует», факты листа описания — строки `details_*` в `values`/`values-en`; число серий и фильмов — `plurals`; даты (`d MMM yyyy`, премьера) и длительность по языку; тип в строке метаданных. Должности группы приходят из провайдера TMDB по-русски («Режиссёр»), показ переводит `crewRole`/`personRole` (список в `CrewRole.kt`). Тест `DetailsLanguageTest`: форматы, роли, исходники трёх файлов без русских литералов и без `stringResource`.
- **Проверено на tv34** (профиль `Profile 1` переключён на English): главная («Trending this week», «Movie · Science Fiction, Action · 2026»), карточка («Watch», «Other releases», «Cast and crew», «Director», «TMDB collection», «6 films», «You are here»). Снимок главной — `a58-polish/1-en-home.jpg`; снимки карточки смотрел на экране, не сохранил.

## Пункт 2. Макеты главной (±4 dp, снимки `a58-polish/`)

Размеры макетов читает тест `HomeMockGeometryTest` прямо из HTML (px / 2 = dp).

| Что | До | После | Макет |
| --- | --- | --- | --- |
| Шапка-скелет | заголовок 624 × 57 px на y = 140, строки 1040/988/728 | заголовок 520 × 72 на y = 128, мета 760 × 32, строки 1000/940/600 × 30 | `state-home-loading.html` |
| Первая плитка скелета | 224 px | 598 px (раскрытая карточка), шаг 248 px | то же |
| Шаг карточек ряда | 256 px (16 dp) | 248 px (12 dp): `RowGap` = 12 dp − 4 dp резерв рамки фокуса | `home.html`, `home-row-loading-more.html` |
| Хвост-скелет и плитка «Повторить» | — | отступ 4 dp справа, тот же шаг | `home-row-loading-more.html` |
| Нет сети: первый ряд | y = 600 px | y = 300 px (`BannerZone` 150 dp вместо героя) | `state-home-offline.html` |

Снимки: `2-before/after-skeleton.jpg`, `3-before/after-row-step.jpg`, `4-before/after-offline.jpg` (до — снимок A58 `a58/6-offline-no-cache-banner.jpg`), макеты `mock-*.jpg`. Скелет снят при замедленной сети (`emu network speed gsm`) в профиле без истории (копия `history.db`).

## Меню — не менялось

- Аватар профиля: по [ДС 7.1](../../design/18-design-system.md) показывается при больше чем одном профиле (на AVD их три), в макете профиль один — расхождение сценария, не ошибка.
- Шаг иконок: у `home.html` круг 36 dp + 8 dp = 44 dp, у `home-menu-open.html` и в ДС для раскрытого меню строка 40 dp + 8 dp = 48 dp; приложение держит один пункт 40 dp в обоих состояниях (иконки не прыгают при раскрытии). Привести к 44 dp значит менять геометрию раскрытого меню против второго макета — решение владельца.

## Не сделано / не проверено

- Карточки «Продолжить просмотр» без сети: в макете подписи под карточкой и верх карточки на 386 px, в приложении подпись внутри карточки и верх на 368 px (≈9 dp). Это устройство `ContinueCard`, не правилось. Заголовок ряда после правки на 322 px против 324.
- Скелет заголовка ряда (полоса вместо текста) на экране не снимался: пока ряды известны, показывается настоящий заголовок (его высота совпала с макетом, ±4 dp); состояние «секции ещё не известны» мгновенное.
- Кнопка «Повторить» баннера без значка `sync`, как в макете.
- Не переведены (вне перечисленного): фильтры/сортировка каталога и поиск, экран раздач и файлов, `SearchSourceSheet` и другие `UserMessage` с готовым русским текстом, `WatchPick.Failed`, `formatSize`, история/избранное (`DAY_MONTH` по-русски), `removePrefix("ещё ")` в `PlaybackChoicePanel`.
- Английский статус просмотра («47 min left» и т. п.) на экране не видел: у проверочного профиля нет истории; только юнит-тест.
- Новый тест `HomeUiLanguageTest` (сообщения и заголовки рядов) написан после правки исходника, без красного прогона. Остальные тесты сначала не компилировались/падали (ожидаемый красный).
- Физический ТВ, читаемость с дивана → A02, не проверено. Повтор по плитке при вернувшейся сети, фокус и прокрутка после ухода с экрана — не перепроверялись.
- Риск (на экране не проверялся): при появлении баннера ряды поднимаются на 150 dp (раньше место героя сохранялось); поведение фокуса в этот момент не смотрел.

## Команды

- Gradle без `--offline`: AAR `nuvio-engine` в кеше worktree не было, взят штатно по `gradle/engine.properties`.
- `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` — 2026-12-14, код 0, 1 мин 50 с, 1394 теста, 0 падений и ошибок, 5 пропусков. JDK 21, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1 (без изменений).
- Красные прогоны: `WatchStatusLanguageTest`, `UserMessagesLanguageTest`, `DetailsLanguageTest`, `HomeMockGeometryTest` — ошибка компиляции (нет API), затем зелёные.
- Эмулятор `tv34`, порт 5632, `-no-window -no-audio -no-snapshot`; остановлен `adb -s emulator-5632 emu kill`.

## Побочные действия на эмуляторе

Подменялась `history.db` приложения (копии: без кеша `home-page:*`, без истории; в конце возвращён исходный файл), скорость/задержка сети эмулятора и частный DNS меняли и вернули (`opportunistic`), язык второго профиля временно English (возвращён исходной БД). При правке профиля случайно открылся диалог «Удалить профиль» — нажата «Отмена», профиль цел. Телевизоры и облака не использовались.

## Изменённые файлы

`ui/design/.../Watch.kt`, `MediaArtworkCard.kt`, `DescriptionBlock.kt`, `MediaRow.kt`, `RowTail.kt`, `Skeleton.kt`, `Tokens.kt`; `app-tv/.../ui/UserMessages.kt`, `components/States.kt`, `components/MetaText.kt`, `home/HomeScreen.kt`, `catalog/BrowseScreens.kt`, `details/DetailsScreen.kt`, `DetailsDescription.kt`, `EpisodeLabels.kt`, `CrewRole.kt` (новый); `values/strings.xml`, `values-en/strings.xml`; тесты `WatchStatusLanguageTest`, `UserMessagesLanguageTest`, `DetailsLanguageTest`, `HomeMockGeometryTest` (новые), `HomeUiLanguageTest`; `remote-web/src/tokens.css` (генерируется); `docs/design/18-design-system.md` (одна строка «Ряды»); `docs/agents/reports/A58-POLISH.md`, `a58-polish/*.jpg`.

## Правки по REV-A58-POLISH (A58-POLISH-FIX, 2026-12-14)

- **F1 · меню.** `TitleAction` хранит `@StringRes labelRes`, `titleMenu` берёт подписи из `rememberProfileText()`; строки `title_menu_*` в `values` и `values-en`. Тест `TitleMenuLanguageTest` (нет кириллицы в `TitleMenu.kt`, у каждой строки есть русская и английская версия, английская без кириллицы) сначала был красным.
- **F2 · названия сериала.** `TmdbCatalogProvider` называет сезон и серию без имени по `config.language` («Season 2» / «Episode 3» для `en*`). Тест `fallback names of seasons and episodes follow the catalog language` в `TmdbCatalogProviderTest` сначала был красным. Роли съёмочной группы («Режиссёр» и др.) не менялись: `crewRole` понимает оба языка.
- **F3 · ответ TorrServer.** Сообщение `UnsupportedVersion` больше не содержит тело ответа `/echo`: «TorrServer version is not supported: MatriX is required.» Версия остаётся только в самой ошибке (для `ConnectionReason`). Тест `raw server answer never reaches the user text` в `UserMessagesLanguageTest` написан после правки, красного прогона не было. Тело в отладочный лог не добавлялось.
- **F4 · офлайн-раскладка и rail: не исправлено.** (1) Шаг иконок rail — пакет A59-P2, не трогался. (2) Подпись «Продолжить» под карточкой вместо подписи внутри требует переделки `MediaArtworkCard` (рамка фокуса `plasmaFocus` сейчас охватывает весь `Column` карточки ряда), без снимков это правка вслепую. (3) Расстояние заголовок→карточки в макете `state-home-offline.html` 19 dp, в дизайн-системе и `home.html` 12 dp; код следует документу (макет сам помечен: при расхождении прав документ), расхождение ≈7 dp оставлено. Остаток сдвига следующего ряда (≈59 dp) в основном из-за подписи под карточкой (≈38 dp) и меньшего зазора между рядами; не измерялось.
- F5 (`toString` сообщения) и F6 (форматтер даты) вне задания, не правились.

Проверки: `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug --offline` — 2026-12-14, код 0, 1 мин 42 с, BUILD SUCCESSFUL. Эмулятор: `adb devices` не был пуст (`emulator-5632` занят), снимки не снимались — не проверено, tv34 занят. Физический ТВ → A02, не проверено.

Файлы: `TitleMenu.kt`, `UserMessages.kt`, `TmdbCatalogProvider.kt`, `values/profile_strings.xml`, `values-en/profile_strings.xml`, тесты `TitleMenuLanguageTest` (новый), `UserMessagesLanguageTest`, `TmdbCatalogProviderTest`.
