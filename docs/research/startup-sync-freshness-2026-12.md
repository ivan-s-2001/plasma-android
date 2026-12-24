# Устаревшие данные на старте во время фонового обмена синхронизации

> **Архив.** Исторический документ от 2026-12-16. Не нормативен: действующие правила — [синхронизация](../14-sync.md), [планировщик](../24-sync-runtime.md), [рекомендации](../29-recommendations.md), [навигация](../25-navigation.md), [производительность UI](../27-ui-performance.md), [реестр решений](../11-decisions.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

Дата исследования: **2026-12-16**. Код приложения не изменялся.

## 0. Контекст и проверка гипотез владельца

Повод (2026-12-16, два ТВ, Google Drive): при запуске приложения главная открылась со старыми данными; в настройках было видно, что в фоне идёт обмен. Возникли опасения: (1) главная остаётся со старыми данными во время обмена и неясно, переключается ли сама; (2) фоновый обмен «ломает многое», в частности рекомендации строятся на старой истории и застревают в кеше на часы. Владелец уточнил, что это **гипотезы**, которые нужно сначала проверить по коду.

### Итог проверки гипотез

| Статус | Что установлено |
| --- | --- |
| **Подтверждено** | Главная открывается мгновенно из локальной Room, не дожидаясь первого обмена. На холодном старте Google Drive (B2) первый обмен выполняет **10–40 последовательных HTTP-запросов** (из-за отсутствия дискового кеша публикаций и последовательного чтения цепочек), что занимает ориентировочно **2–15 с** — за это время пользователь успевает увидеть старые данные и даже открыть настройки. |
| **Опровергнуто** | **Рекомендации НЕ застревают на старой истории на 6 часов (`STALE_MS`).** `RecommendationsRepository` уже реактивно подписан на `history.observeAll()`, `favorites` и `settings`; ключ свежести `signature` уже включает хэш активностей (история + избранное), `seen.size`, настройки и язык. Приход новых данных из обмена делает `upToDate == false` и запускает пересчёт. |
| **Подтверждено (щели меньше исходного опасения, но реальные)** | Найдены **5 конкретных щелей** в текущей реализации:<br>1. **10-минутная ловушка в рекомендациях:** если на старте кеш рекомендаций был пуст или старше 6 ч, пересчёт на *старой* локальной истории успевает стартовать до окончания обмена и выставляет `lastRunMs`, после чего свежая история из обмена ждёт `MIN_INTERVAL_MS` (**10 минут**).<br>2. **Главная не обновляет ряд «Рекомендуем вам» после постановки фокуса:** `HomeScreen` принимает `recommendationsChanged` только пока `!focusRestored` (первые ~100–400 мс). Новый результат после обмена (включая скрытие досмотренных на другом ТВ тайтлов) не появляется до ухода с главной и возврата.<br>3. **«Продолжить просмотр» обновляется прямо под фокусом:** `HomeViewModel._continueRow` переписывается мгновенно при приходе обмена — без защиты фокуса `held`, которая уже есть у рядов каталога (A58). Карточка может сдвинуться под пользователем, а появление ряда сверху сдвигает ряды ниже.<br>4. **`DetailsViewModel._lastViewing` не реактивен:** читается однократно при входе/возврате на карточку; кнопка «Продолжить» на открытой карточке не обновится от пришедшего в фоне обмена.<br>5. **Каталог «Для вас» на первом входе:** выбор сортировки по умолчанию (`FOR_YOU` vs `POPULAR`) фиксируется однократно (`sortDecided = true`); если история ещё не доехала, каталог откроется в `POPULAR` и сам не переключится (хотя пункт в меню сортировки станет доступен). |
| **Не проверено** | Живое время первого обмена Google Drive на реальных ТВ и эмуляторе `tv34` (физические ТВ не трогались, реальные облачные учётки не использовались, эмулятор не запускался; оценка времени дана по коду и трафиковым замерам [SYNC-B2](SYNC-B2.md)). Плавность и фокус на физическом Google TV, 4K HDR → A02, не проверено. |

**Главный вывод:** система уже в основном реактивна (Room → Flow → UI), а масштаб проблемы заметно меньше, чем «фоновый обмен всё ломает на часы». Блокировать старт приложения («заморозку») не нужно — достаточно закрыть 3–4 точечные щели в UI/рекомендациях и, отдельно, ускорить холодный обмен B2.

---

## 1. Как сейчас стартует обмен (факты по коду)

### 1.1. Цепочка запуска

1. `PlasmaApp.onCreate()` ([PlasmaApp.kt:19-25](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/PlasmaApp.kt#L19-L25)) создаёт `AppContainer(this)` и `SyncAndroidLifecycle(this, container.sync)`.
2. В `AppContainer.init` ([AppContainer.kt:254-263](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L254-L263)) асинхронно запускаются:
   - `googleSync.start()`, `oneDriveSync.start()`, `yandexSync.start()` (каждый запускает `CloudSyncController.initialize` на `Dispatchers.IO`, [CloudSyncController.kt:75-119](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt#L75-L119));
   - `switchWatcher.start()` ([SwitchWatcher.kt:38-41](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt#L38-L41) — наблюдает `error` + `status` всех 4 провайдеров для модалки 8b);
   - `appScope.launch(ioDispatcher) { plasmaSync.restore() }`.
3. `SyncAndroidLifecycle.init` ([SyncAndroidLifecycle.kt:21-26](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SyncAndroidLifecycle.kt#L21-L26)):
   - ставит `runtime.onNetworkChanged(false)` до прихода первого `NetworkCallback.onCapabilitiesChanged` с `NET_CAPABILITY_VALIDATED`;
   - вызывает `runtime.start()` (`SyncRuntime.initialize()` на `Dispatchers.IO`: `core.replayUnknown()`, загрузка статусов, создание `SyncScheduler`, подписка на `store.revisions`, [SyncRuntime.kt:85-131](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt#L85-L131));
   - на `onActivityResumed` вызывает `runtime.onForeground()` → `scheduler?.request()` ([SyncAndroidLifecycle.kt:27](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SyncAndroidLifecycle.kt#L27), [SyncRuntime.kt:184](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt#L184)).
4. В `CloudSyncController.restoreConnection()` ([CloudSyncController.kt:85-117](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt#L85-L117)):
   - `provider.restore()` читает зашифрованный OAuth grant;
   - `prepareLocalData()` проверяет миграцию DataStore;
   - `route.restore()` вызывает `SyncRuntime.attachDestination()` ([SyncRuntime.kt:133-153](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncRuntime.kt#L133-L153)), который дожидается `initialization.join()`, привязывает маршрут и регистрирует `SyncProvider` в `SyncScheduler.updateProviders()`;
   - `SyncScheduler.Worker.start()` ([SyncScheduler.kt:143](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncScheduler.kt#L143)) сразу кладёт сигнал в `wake`. Как только `ConnectivityManager` подтвердит валидированную сеть (`connected == true`), воркер запускает первый `exchangeOne(provider)` ([SyncScheduler.kt:177](../../legacy/core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncScheduler.kt#L177)).
5. Параллельно `MainActivity.onCreate()` ([MainActivity.kt:41-62](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/MainActivity.kt#L41-L62)) ждёт только локальный `profileSetup` (`ProfileRepository.initialize()`, [ProfileRepository.kt:186-200](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/ProfileRepository.kt#L186-L200)) и сразу рисует `PlasmaShell` → `HomeScreen`.

### 1.2. Почему первый обмен на Google Drive (B2) заметно долгий

В `CloudFolderDestination.connect().exchange()` ([CloudFolderDestination.kt:167-197](../../legacy/providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudFolderDestination.kt#L167-L197)) и `CloudPublications.exchangeOnce()` ([CloudPublications.kt:54-168](../../legacy/providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt#L54-L168)):

- **Кеш прочитанных публикаций живёт только в памяти процесса:** `private val cache = mutableMapOf<String, CloudPublication>()` ([CloudPublications.kt:38](../../legacy/providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt#L38)). После холодного старта он пуст.
- **Чтение цепочек строго последовательное:** `readChain()` ([CloudPublications.kt:131-154](../../legacy/providers/sync/object-store/src/main/kotlin/app/plasmatv/providers/sync/objectstore/CloudPublications.kt#L131-L154)) перебирает каждого издателя (каждый ТВ в группе + `seed`) и внутри него в цикле `for` скачивает последний `full`-снимок и все последующие `delta` (до `maxDeltas = 16` на ТВ), **включая собственные файлы этого же ТВ**.
- **Структура HTTP-вызовов на холодном старте Google Drive** ([GoogleDrive.kt:69-120](../../legacy/providers/sync/google-drive/src/main/kotlin/app/plasmatv/providers/sync/googledrive/GoogleDrive.kt#L69-L120)):
  1. OAuth refresh `POST oauth2.googleapis.com/token` (если access token старше ~1 ч): 1 запрос.
  2. `active()` → поиск папки `__plasma` (1 `GET drive/v3/files`) + LIST `b2-heads` (1 `GET`) + `GET` каждого файла head (1+ запрос).
  3. `worker.storage.listNamed()` для группы `b2-<group>` (1 `GET`).
  4. `readChain()` для `seed` + ТВ 1 + ТВ 2: от 3 `GET` (минимум, если по 1 `full` и 0 `delta`) до **35+ `GET`** (при 16 `delta` у каждого ТВ и/или multipart-частях).
  5. При наличии локальных неотправленных изменений: +1 `PUT` + 1 контрольный `GET`.
- **Оценка длительности (по коду, не замерено вживую):** при типичной задержке Google Drive REST API 200–400 мс на последовательный запрос холодный обмен из 10–35 запросов занимает **~2–15 секунд** (при плохом Wi-Fi или 3+ ТВ — ещё дольше). Для сравнения: прогретый обмен без правок делает **1 LIST** (см. [SYNC-B2](SYNC-B2.md#трафик-трёх-тв)), а Plasma Sync использует серверный курсор и отдаёт только новые пакеты за 1–2 запроса (~0,2–1 с).

---

## 2. Таблица зависимостей экранов и кешей от синхронизируемых данных

Все синхронизируемые данные после слияния записываются в Room: `progress`/`watched` (обновляют Room-таблицы), `profiles` (обновляют таблицу `profiles`) и `shared_records` (инкрементируют `SIGNIFICANT_REVISION`, на который подписан `SharedData.observe()`, [SharedData.kt:18-20](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/SharedData.kt#L18-L20)).

| Экран / подсистема | Что зависит от синхронизации | Источник и механизм чтения (`file:line`) | Обновляется само после обмена? | Проблемы / ограничения |
| --- | --- | --- | --- | --- |
| **Главная: «Продолжить просмотр»** | `progress`, `watched` (Continue + UpNext) | `HomeViewModel.init`: `combine(history.observeContinue(15), history.observeUpNext(), ...)` ([CatalogViewModels.kt:134-188](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L134-L188)) | **Да** (реактивный Room Flow) | Обновляется **прямо под фокусом**: нет буфера `held`, как у A58. Появление/перестановка карточек может дёрнуть фокус; появление ряда сверху сдвигает ряды ниже. |
| **Главная: «Рекомендуем вам»** | `progress`, `watched`, `favorites`, `reco.useHistory`, `reco.resetAt`, `ui.language` | `RecommendationsRepository` (реактивный `combine`, [RecommendationsRepository.kt:205-225](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L205-L225)) → `HomeScreen` ([HomeScreen.kt:78-81](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt#L78-L81)) | **Частично: данные пересчитываются, но UI на главной не обновляется** | 1) `HomeScreen` вызывает `vm.showRecommendations()` только пока `!focusRestored` — после первых ~100–400 мс новый расчёт (и даже фильтрация `seen`) не попадает на главную до ухода и возврата.<br>2) Если старый расчёт успел запуститься на старте, свежая история ждёт `MIN_INTERVAL_MS` (**10 мин**, [RecommendationsRepository.kt:246-247](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L246-L247)). |
| **Главная: порядок 7 жанровых рядов** | `genreProfile` из `recommendations.latest` | `CatalogFeed.startOrdering()` ([CatalogFeed.kt:257-288](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/CatalogFeed.kt#L257-L288)) | **Да** (безопасно) | Переупорядочивает только ряды ниже `focusIndex`, которые ещё не запрашивались (`!entry.asked`). Образцовая реализация. |
| **Статусы просмотра на постерах** | `progress`, `watched`, настройка `posterWatchStatus` | `PlasmaShell`: `container.watchStates.collectAsState()` + `settings?.posterWatchStatus` → `CompositionLocalProvider` ([PlasmaShell.kt:103,139-140](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/PlasmaShell.kt#L103)) | **Да** (реактивный Flow) | Геометрию и порядок карточек не меняет, фокус не ломает. |
| **Избранное (`FavoritesScreen`)** | `favorites`, `progress`/`watched` («Не смотрел», «Новые серии»), `ui.language` | `FavoritesRepository.entries` ([FavoritesRepository.kt:55-70](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/FavoritesRepository.kt#L55-L70)) → `FavoritesViewModel` ([FavoritesScreen.kt:48-96](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/favorites/FavoritesScreen.kt#L48-L96)) | **Да** (реактивный Flow) | Реактивно подтягивает и новые закладки, и их TMDB-детали; при изменении сетки под фокусом возможен сдвиг элемента, если пользователь уже внутри экрана. |
| **История (`HistoryScreen`)** | `progress`, `watched` | `HistoryViewModel.entries`: `history.observeHistory()` ([HistoryScreen.kt:97-98](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/history/HistoryScreen.kt#L97-L98)) | **Да** (реактивный Flow) | Полностью реактивна к Room. |
| **Карточка тайтла (`DetailsScreen`)** | `watchedEpisodes`, `favorites`, `watchStates`, `autoPick`, **`_lastViewing`** | `DetailsViewModel`: `watchedEpisodes` и `autoPick` — Flow ([CatalogViewModels.kt:300,397](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L300)); `_lastViewing` — однократный `h.latestFor(id)` ([CatalogViewModels.kt:388-396](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L388-L396)) | **Частично** (`_lastViewing` — **нет**) | Если обмен пришёл, пока открыта карточка, кнопка «Продолжить» (позиция/серия) не обновится до перезахода. |
| **Каталог: «Для вас» и чипы жанров** | `recommendations.available`, `recommendations.latest`, `reco.useHistory` | `CatalogBrowseViewModel`: `forYou` — реактивный Flow ([BrowseViewModels.kt:449-462](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/BrowseViewModels.kt#L449-L462)); выбор дефолта `sortDecided` и порядок жанров `orderGenresByTaste` — однократно ([BrowseViewModels.kt:475-482,529](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/BrowseViewModels.kt#L475-L482)) | **Частично** | Пункт «Для вас» появляется/скрывается реактивно (и сбрасывает `FOR_YOU → POPULAR` при выключении). Дефолт при входе без истории остаётся `POPULAR`. Порядок чипов жанров заморожен осознанно (решение 2026-11-25). |
| **Android TV Watch Next** | `continue`, `favorites`, `history`, `ui.language`, `tmdbProxyUrl` | `AppContainer.init` → `WatchNextUpdates.observe(...)` ([AppContainer.kt:286-331](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L286-L331), [WatchNextUpdates.kt:50-120](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt#L50-L120)) | **Да** (реактивный Flow) | Полностью реактивен, обновляет системный канал сам. |
| **Настройки профиля (язык, автовыбор, анимации и др.)** | `settings` (SHARED) | `SettingsRepository.settings` через `shared.observe()` ([SettingsRepository.kt:438-445](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/SettingsRepository.kt#L438-L445)); смена языка/конфига каталога триггерит `CatalogCacheReset` ([AppContainer.kt:277-285](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L277-L285), [CatalogCacheReset.kt:38-54](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt#L38-L54)) | **Да** (реактивный Flow) | При смене языка из облака `CatalogCacheReset` автоматически сбрасывает кеши каталога/рекомендаций, `MainActivity` переключает `ProfileLanguage`, `HomeViewModel.configure()` перезагружает ряды. |
| **Сводка скорости сети (AutoPick)** | `device-speed:<hash>` (SHARED) | `NetworkSpeedStore` подписан на `shared.observe(DEVICE_SPEED_SECTION)` ([NetworkSpeed.kt:233](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/NetworkSpeed.kt#L233)) | **Да** (реактивный Flow) | Обновляется автоматически. |
| **Профили** | `profiles` (список, имя, цвет, PIN) | `ProfileRepository.profiles` (`dao.observeProfiles()`, [ProfileRepository.kt:184](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/ProfileRepository.kt#L184)); удаление активного ловит `AppContainer.init` ([AppContainer.kt:267-268](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L267-L268)) | **Да** (кроме авто-выбора на старте) | Список профилей и удаление активного реактивны. Если на старте профиль уже авто-выбран, а с другого ТВ пришёл второй профиль или PIN — текущая сессия не выкидывает пользователя (для ТВ это ожидаемо). |

---

## 3. Индустриальная практика

| Класс приложений | Примеры | Как решают «локальные данные устарели на старте» | Источник |
| --- | --- | --- | --- |
| **Local-first рабочие инструменты** | Linear, Notion, Figma, Things Cloud, Apple Notes/iCloud, Google Keep | **Никогда не блокируют повторный запуск.** UI мгновенно рендерится из локальной БД (SQLite/IndexedDB — Single Source of Truth), в фоне подтягиваются дельты по монотонному курсору (`lastSyncId`), граф объектов обновляется реактивно. Блокирующий **Full Bootstrap** используется *только* при первом входе на пустом клиенте или когда курсор необратимо отстал. | [Ink & Switch: Local-First Software (2019)](https://www.inkandswitch.com/essay/local-first/), [Android Developers: Offline-First Architecture](https://developer.android.com/topic/architecture/data-layer/offline-first), [Linear Sync Engine / Scaling](https://linear.app/now/scaling-the-linear-sync-engine) (2024–2025), [Things Cloud / Swift rewrite](https://culturedcode.com/things/blog/) |
| **HTTP / клиентское кеширование** | SWR, TanStack Query, кэши Android/iOS | Паттерн **Stale-While-Revalidate (RFC 5861)**: мгновенно отдать локальную копию, параллельно выполнить ревалидацию и мягко обновить UI; скелетон — только при полностью пустом кеше. | [RFC 5861 (2010)](https://datatracker.ietf.org/doc/html/rfc5861) |
| **Медиаплееры с синхронизацией (ТВ / домашний сервер)** | Plex, Jellyfin, Kodi + Trakt | В Kodi синхронный «Trakt Sync on Startup» признан **антипаттерном**: он замораживает виджеты «Continue Watching» на секунды/минуты или вызывает скачки карточек под фокусом; сообщество либо отключает блокирующий старт-синк в пользу фонового, либо держит центральный сервер (Plex/Jellyfin), у которого состояние уже актуально. | [Kodi Trakt Add-on](https://kodi.tv/addons/omega/script.trakt/), обсуждения сообщества Kodi/OSMC/Plex/Jellyfin (2023–2026) |
| **Стриминг-приложения на ТВ** | Netflix, YouTube TV, Spotify | Клиент-серверные сервисы (не local-first): на старте показывают скелетоны до ответа API, но **после посадки фокуса** на ряд избегают перестроения активного ряда под курсором (стабильные ключи, `focusRestorer`, отложенное применение обновлений вне фокуса). Микро-индикаторы «Syncing…» в углу экрана на ТВ (10-foot UI) либо не используются, либо плохо различимы с дивана. | [Android TV Compose Focus & BringIntoView](https://developer.android.com/develop/ui/compose/touch-input/focus) |

**Вывод из практики:** для local-first TV-приложения стандарт — **мгновенный старт из локальной БД + быстрая фоновая дельта + реактивное обновление UI с защитой фокуса**. Блокирующий сплэш оправдан только на пустом устройстве (bootstrap).

---

## 4. Варианты для Plasma TV

### Вариант A: Короткое ожидание UI на старте (до X с или до первого LIST)

Главная (или ряды, зависящие от истории) ждёт завершения первого обмена не дольше `X` секунд (например, 1,5–2 с), затем показывает локальные данные.

- **Важное разграничение с решением владельца о таймаутах:** решение владельца запрещает фиксированный таймаут на *сам обмен/передачу* (используется stall-дедлайн 240 с на отсутствие прогресса, [24-sync-runtime.md](../24-sync-runtime.md)). Граница ожидания UI (`X` с) **не отменяет** обмен — она лишь ограничивает время, которое UI ждёт перед показом локального кеша, а обмен продолжает идти в фоне. Поэтому формально это не противоречит запрету на таймаут обмена.
- **Плюсы:** если обмен уложился в `X` с (например, Plasma Sync в LAN за 0,3 с), пользователь сразу видит свежие данные без перестроения рядов.
- **Минусы:**
  - При текущем холодном обмене Google Drive B2 (2–15 с) окно `1,5–2 с` почти никогда не успеет завершиться — пользователь просто получит лишнюю задержку 2 с на **каждом** запуске (даже когда на другом ТВ ничего не менялось!), а потом всё равно увидит старые данные.
  - Ожидание «до первого LIST» не решает задачу: сам LIST в B2 лишь перечисляет имена файлов; чтобы применить данные, нужно скачать новые дельты/снимки.
  - Ухудшает субъективную скорость запуска («холодный старт до управляемой карточки», [27-ui-performance.md](../27-ui-performance.md)).
- **Трудоёмкость:** средняя (сигнал «первый проход завершён» из `SyncRuntime`, состояние ожидания в `HomeScreen`/скелетоны).

### Вариант B: Реактивный stale-while-revalidate + закрытие 4 щелей + защита фокуса A58

Локальные данные показываются сразу, как сейчас. Закрываются конкретные щели, найденные в §2:
1. В `RecommendationsRepository`: убрать 10-минутную блокировку после стартового пересчёта (см. §5).
2. В `HomeViewModel` / `HomeScreen`: переиспользовать механизм `held` из `CatalogFeed` (A58) для «Продолжить просмотр» и «Рекомендуем вам» (см. §7).
3. В `DetailsViewModel`: перевести `_lastViewing` на реактивный `Flow` из `WatchHistory`.
4. (Опционально) В `CatalogBrowseViewModel`: если пользователь открыл каталог, когда история ещё не приехала, и ничего не менял вручную, можно оставить как есть или переключать только до первого взаимодействия.

- **Плюсы:**
  - Мгновенный старт и полная работа офлайн (соответствует [14-sync.md](../14-sync.md)).
  - Никаких лишних задержек при каждом запуске, когда изменений не было.
  - Рекомендации, «Продолжить» и карточка гарантированно приходят к свежему состоянию без перезапуска и без прыжков фокуса.
  - Не добавляет новых элементов и анимаций на главную (ноль влияния на бюджет GPU 10 мс из [27-ui-performance.md](../27-ui-performance.md)).
- **Минусы:** в первые несколько секунд после запуска (пока идёт холодный обмен Google Drive) пользователь видит локальные данные; если обмен идёт долго (5–15 с), обновление «Продолжить»/«Рекомендуем» произойдёт не мгновенно, а после завершения обмена и ухода фокуса с активного ряда.
- **Трудоёмкость:** **малая** (точечные правки в 3–4 существующих классах, переиспользование готовой схемы `held` из `CatalogFeed`).

### Вариант C: Гибрид (B + индикатор «Обновляем данные…» + скелетоны для старых данных)

Вариант B плюс ненавязчивый индикатор первого обмена на главной; ряды, зависящие от истории, показывают скелетон до конца первого обмена, если локальные данные старше порога (например, >1 ч).

- **Плюсы:** пользователь видит, что синхронизация ещё идёт, и не пугается «старых» данных в «Продолжить просмотр».
- **Минусы:**
  - **Риск по GPU и UX на ТВ ([27-ui-performance.md](../27-ui-performance.md)):** на главной запрещены бесконечные анимации (крутящийся спиннер стоит полный кадр на Mali-G52 при бюджете ≤ 10 мс); статичный мелкий бейдж плохо читается с дивана и визуально шумит на hero.
  - **Скелетон вместо «Продолжить просмотр» вреден при обычном сценарии:** если пользователь смотрел только этот ТВ вчера (данные старше порога), а на втором ТВ ничего не менялось — он увидит пустой скелетон на 5–15 с вместо своего сериала, который уже лежит локально! А при плохом интернете — вообще будет ждать, хотя локально всё готово.
- **Трудоёмкость:** средняя–высокая (новый UI-элемент на главной, проверка по макету ±4 dp, замеры GPU, порог устаревания).

### Вариант D (ортогональный рычаг): Ускорение самого холодного обмена B2

Не меняя протокол B2 в облаке, устранить главную причину долгого холодного обмена (2–15 с) в `CloudPublications` / `CloudFolderDestination`:
1. **Персистентный кеш неизменяемых публикаций B2** (в Room или файле кеша) по `(routeId, fileId, logicalName)` — файлы `tv-<device>-<n>-full/delta` и `b2-heads` неизменяемы! На холодном старте все уже прочитанные ранее публикации берутся с диска (0 GET), скачиваются **только** новые дельты с другого ТВ.
2. **Параллельное чтение** новых файлов цепочек (ограниченным окном, как `TRANSFER_PARALLELISM = 8` при enrollment) вместо последовательного цикла `for`.
3. **Кеширование ID папок Drive** (`__plasma`, `b2-<group>`) с fallback при 404.

- **Эффект:** холодный старт без изменений на другом ТВ сокращается с **10–35 GET (3–15 с)** до **2 LIST (~0,4–0,8 с)**; с 1–2 новыми дельтами с другого ТВ — до **2 LIST + 1–2 GET (~0,8–1,5 с)**.
- **Плюсы:** лечит **корень проблемы** (долгий обмен на старте) вместо маскировки его сплэшами и индикаторами; экономит квоту Google Drive / OneDrive / Яндекс Диска и трафик.
- **Минусы:** требуется аккуратная работа с Room/кешем и очистка при смене группы/выходе из аккаунта (инварианты B2 и `ProductB2ReliabilityTest` остаются нетронутыми).
- **Трудоёмкость:** средняя.

### Сравнение вариантов

| Критерий | A (ожидание UI) | B (реактивный + фикс щелей) | C (гибрид + индикатор/скелетоны) | D (ускорение холодного B2) |
| --- | --- | --- | --- | --- |
| Скорость холодного старта UI | Хуже (+1,5–2 с всегда) | Мгновенно | Скелетон на «Продолжить» | Мгновенно |
| Время до свежих данных на главной | 2–15 с (если не успел в X) | 2–15 с (сразу после обмена) | 2–15 с | **~0,5–1,5 с** |
| Влияние на GPU главной (бюджет 10 мс) | Нет | Нет | Риск (индикатор/перерисовки) | Нет |
| Риск сломать офлайн / медленную сеть | Задержка старта | Нет | Скелетон вместо локального | Нет |
| Трудоёмкость | Средняя | **Малая** | Средняя–высокая | Средняя |

---

## 5. Рекомендации конкретно: кеш, инвалидация и цена в запросах TMDB

### 5.1. Как устроено сейчас (факты по коду)

- **Инвалидация по версии данных уже реализована:** `signature(inputs, use, resetAt, language)` ([RecommendationsRepository.kt:374-377](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L374-L377)) вычисляется из `activities` (отсортированный список `media.key + "=" + round(weight*10)`) и `inputs.seen.size` плюс настройки/язык. Проверка `upToDate` ([RecommendationsRepository.kt:242](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L242)) требует **совпадения `signature`** и возраста `< 6 ч` (`STALE_MS`).
- **Стоимость пересчёта в запросах TMDB (с учётом A60):**
  - `RecoCalculator` ([RecoCalculator.kt:61-76,105](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecoCalculator.kt#L61-L76)) хранит `related:<mediaId>:<lang>` в Room **24 часа** и ограничивает прогон `MAX_REQUESTS = 10`.
  - Если обмен принес **1–2 новых просмотра**, попавших в топ-8 опорных: пересчёт делает **1–2 запроса** `/recommendations` (+ 0–2 запроса жанров, если карточка не встречалась в `known`/`favorites`); остальные 6–7 опорных берутся из `related:*` (0 запросов).
  - Если обмен принес просмотры, которые **не изменили топ-8 опорных**, а только расширили `seen`: **0 запросов TMDB**, локальный пересчёт занимает **12–23 мс** (подтверждено замерами на `tv34` в [29-recommendations.md](../29-recommendations.md#реализация-2026-11-24)).
  - Таким образом, пересчёт после прихода новой истории из синхронизации **очень дёшев** и не нарушает политику экономии TMDB (A60).

### 5.2. Что нужно починить в рекомендациях

1. **Убрать «10-минутную ловушку» на старте (`MIN_INTERVAL_MS`):**
   - Сейчас `STARTUP_DELAY_MS = 10_000L` используется только когда `stored != null` ([RecommendationsRepository.kt:224](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L224)). Если `stored == null` или старше 6 ч, пересчёт на старой локальной истории успевает выполнить `lastRunMs = clock()` ([RecommendationsRepository.kt:248](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L248)), и пришедшая через 3–15 с история из облака попадает в `delay(10 min)`.
   - **Решение:**
     - Вариант 1 (простой): не ограничивать `MIN_INTERVAL_MS` первый пересчёт после того, как сменилась `signature` в результате внешнего изменения (или сбрасывать/сокращать интервал для *первого* пересчёта после смены истории в первые 60 с после запуска).
     - Вариант 2 (чище): при активном первом обмене (`sync.status` в `RUNNING` на старте) сдвигать стартовый `stale`-пересчёт рекомендаций до завершения первого обмена (или использовать общий сигнал «первый обмен завершён» с верхним окном ожидания, например 15 с), чтобы не делать двойную работу (сначала на старой истории, потом на новой).
2. **Обновлять ряд на главной не «только до `focusRestored`», а по правилу A58 (см. §7).**
3. **Уточнить `signature` для `seen`:** сейчас в `signature` входит только `inputs.seen.size` ([RecommendationsRepository.kt:376](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L376)). Если один тайтл убрали из истории и один добавили, `seen.size` не изменится — лучше хэшировать множество `seen` (или `seen.hashCode()` — в Kotlin `Set.hashCode()` не зависит от порядка и стоит микросекунды).

---

## 6. Где «заморозка» оправдана, а где нет

| Ситуация | «Заморозка» оправдана? | Обоснование |
| --- | --- | --- |
| **Смена набора данных (модалка 8b)** | **Да (уже реализовано)** | Локальный и облачный наборы принадлежат разным группам ([14-sync.md](../14-sync.md#свёртка-и-смена-набора), `SyncSwitchPromptHost`). Продолжать работу поверх старого набора нельзя — новые записи создадут потерю или конфликт. |
| **Первый запуск после установки / сброса (bootstrap в онбординге)** | **Да (уже реализовано)** | Пустой ТВ ([решение 2026-12-10](../11-decisions.md#2026-12-10-владелец-пустой-тв-молча-берёт-данные-из-облака)): локальных данных ещё нет, показывать пользователю нечего; прогресс виден через `TransferProgress` («N из M»). |
| **Обычный холодный/тёплый старт настроенного ТВ** | **Нет** | Противоречит local-first и [14-sync.md](../14-sync.md#подтверждённая-граница) («Сеть не блокирует локальную запись или playback»). При медленном облаке или без интернета ТВ должен открываться мгновенно. |
| **Фоновый периодический обмен во время работы / просмотра** | **Нет** | Не должен прерывать навигацию и воспроизведение. |

---

## 7. Фокус и UX: как обновлять ряды под пользователем (переиспользование A58)

В кодовой базе уже есть **три готовых, проверенных механизма** (реестр [shared-components.md](../agents/shared-components.md), правило владельца 2026-12-15 «сначала переиспользовать готовое»):

1. **`CatalogFeed.Entry.held` + `replacesShownCards()` + сброс в `approach()`** ([CatalogFeed.kt:80,166,173-182,294-302](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/CatalogFeed.kt#L80)):
   - Если фоновое обновление меняет состав карточек ряда, **который сейчас в фокусе**, новое состояние не публикуется — кладётся в `held`.
   - Как только пользователь уводит фокус на другой ряд (`approach(sectionId)`), `held` публикуется мгновенно.
2. **`CatalogFeed.reorder()`** ([CatalogFeed.kt:269-288](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/CatalogFeed.kt#L269-L288)):
   - Переупорядочивает жанровые ряды только **ниже** `focusIndex` и только те, которые ещё не запрашивались.
3. **`hideEmptyRows()`** ([HomeRows.kt](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeRows.kt), [HomeScreen.kt:69-70](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt#L69-L70)):
   - Удаляет пустой ряд только ниже фокуса или вне экрана, чтобы ряды не «прыгали» вверх под пользователем.

### Как применить ту же политику к «Продолжить просмотр» и «Рекомендуем вам»

| Событие после обмена | Если фокус в **этом** ряду | Если фокус **ниже** этого ряда | Если фокус **выше** этого ряда (или ещё не встал) |
| --- | --- | --- | --- |
| **Обновился состав уже показанного ряда** (новые карточки / порядок / скрытие `seen`) | **Отложить в `held`**, применить при уходе фокуса из ряда (в `approach()`) или при следующем входе на главную. | **Применить сразу** (высота и число рядов выше фокуса не меняются, сдвига нет). | **Применить сразу** (ниже фокуса, сдвига нет). |
| **Ряд появился из пустого состояния** (раньше не было, после обмена появился) | — (ряда не было) | **Отложить** до возврата наверх / следующего входа (вставка выше фокуса сдвинет текущий ряд вниз). | **Применить сразу** (до `focusRestored`, или если фокус на «Продолжить» и ниже появился «Рекомендуем вам»). |
| **Ряд стал пустым** (например, последний тайтл «Продолжить» досмотрен на другом ТВ) | **Отложить в `held`**, убрать после ухода фокуса из ряда (не выдёргивать карточку из-под курсора). | **Отложить** до возврата наверх / следующего входа (удаление выше фокуса сдвинет текущий ряд вверх). | **Убрать сразу** (как `hideEmptyRows` ниже фокуса). |
| **Обновился только прогресс / статус на уже показанной карточке** (`LocalWatchStates`) | **Применить сразу** (геометрия и ключи не меняются, фокус стабилен). | **Применить сразу**. | **Применить сразу**. |

Это полностью закрывает обе крайности:
- «Рекомендуем вам» перестаёт «замораживаться навсегда» после первых 200 мс: пока пользователь смотрит «Продолжить просмотр» или «В тренде», ряд рекомендаций спокойно обновится в фоне, и при переходе в него там уже будут свежие рекомендации.
- «Продолжить просмотр» перестаёт дёргаться прямо под курсором, если пользователь уже навёлся на карточку, пока шёл обмен.

---

## 8. Рекомендация

**Рекомендуется связка: Вариант B (первым шагом, малая трудоёмкость) + Вариант D (вторым шагом, устранение первопричины долгого холодного обмена).**

Обоснование:
1. **Соразмерность:** по фактам кода 80% экранов уже реактивны, а рекомендации уже привязаны к `signature` истории. Городить блокирующий сплэш (A) или скелетоны/индикаторы с риском для GPU и офлайн-старта (C) неоправданно.
2. **Вариант B** за несколько небольших точечных правок убирает все наблюдаемые баги свежести и фокуса (10-минутная ловушка рекомендаций, «замороженный» ряд рекомендаций на главной, обновление «Продолжить» под фокусом, не-реактивный `_lastViewing` в карточке), переиспользуя уже существующую политику `held` из A58.
3. **Вариант D** сокращает холодный обмен Google Drive B2 с 2–15 с до ~0,5–1,5 с за счёт дискового кеша неизменяемых публикаций и параллельного чтения новых дельт — после этого окно «устаревших данных на старте» в большинстве случаев вообще перестаёт быть заметным глазу.

### Предлагаемые задачи

1. **`SYNC-UI-HOLD` (Вариант B, часть 1 — главная):** применить политику `held` (как в `CatalogFeed` A58) к `_continueRow` и `_recommendationRow` в `HomeViewModel`/`HomeScreen`: обновлять ряд вне фокуса сразу (если не сдвигает ряд с фокусом), а под фокусом — откладывать до ухода фокуса (`approach`).
2. **`RECO-SYNC-FRESH` (Вариант B, часть 2 — рекомендации):** в `RecommendationsRepository` убрать 10-минутную задержку `MIN_INTERVAL_MS` для обновления от пришедшего обмена на старте (или отложить стартовый `stale`-пересчёт на время первого обмена), заменить `inputs.seen.size` в `signature` на хэш множества `seen`.
3. **`DETAILS-REACTIVE-LAST` (Вариант B, часть 3 — карточка):** перевести `DetailsViewModel._lastViewing` с однократного `h.latestFor(id)` на реактивный `Flow` из `WatchHistory`, чтобы кнопка «Продолжить» обновлялась при приходе обмена.
4. **`SYNC-B2-COLD-CACHE` (Вариант D — ускорение холодного обмена B2):** добавить персистентный кеш неизменяемых публикаций B2 (`fileId → CloudPublication`) и параллельное чтение новых файлов цепочек (`TRANSFER_PARALLELISM`), чтобы холодный старт не перекачивал все снимки и дельты заново.

---

## Открытые вопросы

- **Q1:** Нужен ли всё же ненавязчивый статичный индикатор первого обмена на главной (из Варианта C), или после ускорения холодного обмена B2 (`SYNC-B2-COLD-CACHE`, ~0,5–1,5 с) и исправления реактивности главной (`SYNC-UI-HOLD`) он избыточен?
- **Q2:** Для `CatalogBrowseViewModel` (каталог): если пользователь успел открыть «Каталог» до прихода истории из первого обмена (каталог открылся в «Популярные»), оставлять его в «Популярные» до следующего входа в раздел или переключать на «Для вас», если пользователь ещё не трогал сетку?
- **Q3:** Замерить ли на следующем прогоне на реальных ТВ (A02) фактическое время первого холодного обмена Google Drive (по логам `PlasmaSync` / `SyncHttpLogging`) до и после `SYNC-B2-COLD-CACHE`?
