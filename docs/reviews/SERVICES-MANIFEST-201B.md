# 201b · SERVICES-MANIFEST part 2 — отчёт

Дата работы: 2026-12-19 (локальное +05; часы эмулятора +06).

## 1. Пункты приёмки (спека `.orchestration/queue/201-services-manifest.md`, пункты 2–6)

| Пункт | Статус | Evidence |
| --- | --- | --- |
| 2. Репозиторий списков служб: подпись Ed25519 с встроенным ключом, bundled → Pages → jsDelivr с таймаутом вне главного потока, не чаще раза в 24 ч, кеш последней хорошей копии, Flow, анти-откат по `issued`, отклонение плохой подписи/неизвестной схемы | выполнено | `app-tv/src/main/kotlin/app/plasmatv/tv/data/services/ServiceManifestRepository.kt`, `ServiceManifest.kt`, `PagesFirstManifestFetcher.kt`, `DataStoreManifestCache.kt`; верификатор `core/network/src/main/kotlin/app/plasmatv/core/network/services/Ed25519.kt`; тесты `ServiceManifestRepositoryTest` (8), `PagesFirstManifestFetcherTest` (2), `Ed25519Test` (6) |
| 3. TMDB: отдельные кандидаты API и изображений; файловер на существующем механизме JacRed (общий `FailoverTiming`, без второго механизма); URL пользователя первым; ключ только выбранному API-хосту; миграция старого `proxyUrl`; ключ кеша рекомендаций | выполнено | `providers/catalog/tmdb/.../TmdbCatalogProvider.kt` (`apiCandidates`/`imageCandidates`, миграция, срезка учётных данных), `TmdbHostFailover.kt`; `core/network/FailoverTiming.kt` (ссылается `DefaultSearchCoordinator`); `app-tv/.../recommendations/RecommendationsRepository.kt` (`configKey` + `issuedMs`); тесты `TmdbFailoverTest` (4), остальные 57 тестов модуля |
| 4. Встроенный список JacRed из манифеста | выполнено | `app-tv/.../data/SearchServerSettings.kt` (`sharedSearchServers`, `restoreBuiltins`), `ServiceManifest.jacredServers()`; `ManifestJacredServersTest` (3) |
| 5. Секция «Прокси TMDB» на механизмах экрана JacRed; без новых токенов и литеральных `.dp`/`Color(0x…)`; строки ru+en | выполнено | `app-tv/.../ui/settings/TmdbProxySection.kt`, `TmdbProxyChecks.kt`, `SettingsScreen.kt`; `values/strings.xml`, `values-en/strings.xml`; тесты `TmdbProxyChecksTest` (6), `SettingsMenuRhythmTest`, `SettingsPageHeaderTest`, `SearchServerSettingsTest` |
| 6. Точечные правки документов | выполнено | `docs/32-search-plan.md`, `docs/agents/shared-components.md` (записи FailoverTiming и ServiceManifestRepository), `docs/10-roadmap.md`, `docs/11-decisions.md`; `check-links.py` exit 0 |

## 2. Прогоны (команда → код выхода → время)

- `./gradlew test` → 0 → 13m6s (первый полный прогон); после правки подписи → 0 → 57s; до этого → 0 → 58s. Flaky `:remote:server` не падал ни в одном прогоне.
- `./gradlew :app-tv:assembleDebug` → 0 → 15s; после правки подписи → 0 → 5s. APK содержит `assets/services.json` + `.sig`.
- `./gradlew :app-tv:lintDebug` → 0 → 1m21s; финальное состояние: `:app-tv:lintDebug :app-tv:assembleDebugAndroidTest` → 0 → 1m13s.
- `python3 tools/services-manifest.py verify services/services.json` → 0.
- `python3 tools/check-privacy.py` → 0, 0 находок.
- `python3 docs/agents/check-links.py docs/32-search-plan.md docs/agents/shared-components.md docs/10-roadmap.md docs/11-decisions.md` → 0.
- `python3 tools/check-i18n-literals.py` → 0.
- Адресные: `:core:network:test --tests '*Ed25519Test*'` → 0 (6/6); `:app-tv:testDebugUnitTest --tests '*services*'` → 0 (10/10); `:providers:catalog:tmdb:test` → 0 (57); `*Settings*`/`*SearchServer*` → 0 (114).

## 3. Мутации (после коммитов, откат `git checkout -- <файл>`)

- M1: снять `.trim()` в `PagesFirstManifestFetcher` → `PagesFirstManifestFetcherTest` BUILD FAILED (exit 1).
- M2: инвертировать анти-откат (`issuedMs >= baseline` → `<=`) → `ServiceManifestRepositoryTest` BUILD FAILED (exit 1).
- M3: снять паузу файловера (`pausedUntil[host] = ...` → прошлое время) → `TmdbFailoverTest` BUILD FAILED (exit 1).
- Все три мутации пойманы тестами; дерево чистое после откатов.

## 4. Дефект, найденный проверкой и исправленный

Файл `.sig` — base64-текст с переводом строки; сырые байты не проходили верификацию (тест «bundled pair verifies» упал до правки). Правка: нормализация в точные байты на обоих входах — `PagesFirstManifestFetcher.tryBase` и `AppContainer.bundledServiceManifest`; покрыто тестами `PagesFirstManifestFetcherTest` (перевод строки) и `ServiceManifestRepositoryTest` (bundled-пара).

## 5. Визуальная проверка (эмулятор `tv34`, образ Android 34 TV, emulator 37.2.13.0)

- `adb devices` до работы: пусто; свой экземпляр закрыт после задачи (`adb devices` пусто).
- Установлен debug-APK (`app.plasmatv.tv.debug`, не устаревший `app.plasmatv.tv`); главный экран загружает каталог по манифесту.
- Settings → «TMDB proxy»: секция показывает хосты манифеста (`api.themoviedb.org`, `api.tmdb.org`, `apitmdb.cub.*`) с меткой `manifest` и статусом «Not checked»; фокус виден на каждом шаге D-pad (Custom proxy → Check all → 5 API-зеркал → image-зеркала), секция прокручивается за фокусом.
- Секция «Release search» (JacRed) снята рядом: те же строки/статусы/механизм.
- Локаль устройства — английская; русские строки есть в `values/`, визуально проверена английская раскладка. Скриншоты в `/tmp/opencode/plasma-201/` (вне репозитория).
- Реальный TMDB-ключ в тестах и на эмуляторе не использовался; физические ТВ не трогались.

## 6. Что НЕ проверено

- Аппаратная приёмка на физическом ТВ → A02, не проверено.
- Живая выборка Pages/jsDelivr на устройстве: на эмуляторе показаны хосты манифеста, источник (bundled против remote) на устройстве не различался; порядок источников покрыт юнит-тестами.
- Live-тесты провайдеров пропущены (переменные окружения не заданы).
- Визуальная проверка русской локали не выполнялась.

## 7. Риски и вопросы

Блокирующих нет. Коммиты сделаны по шагам контракта (6 коммитов), не пушились; `plasma-media/services` не трогался; ключ подписи не читался и не печатался.

## 8. Версии инструментов

JDK 21; Android SDK build-tools 36.0.0; emulator 37.2.13.0, AVD `tv34`; Gradle wrapper из `gradle/`; pnpm/Node не затрагивались.

## 9. Изменённые файлы

`core/network/src/main/kotlin/app/plasmatv/core/network/{FailoverTiming.kt,services/Ed25519.kt}`, `core/network/src/test/.../services/Ed25519Test.kt`, `core/torrent-search/src/main/.../DefaultSearchCoordinator.kt`, `providers/catalog/tmdb/src/{main,test}/.../{TmdbCatalogProvider.kt,TmdbHostFailover.kt,TmdbFailoverTest.kt, + 6 тестов}`, `app-tv/src/main/.../{di/AppContainer.kt,data/{SearchServerSettings.kt,SearchServerStorage.kt,SettingsRepository.kt,recommendations/RecommendationsRepository.kt,services/*},ui/settings/{TmdbProxySection.kt,TmdbProxyChecks.kt,SettingsScreen.kt,SearchServersSection.kt}}`, `app-tv/src/{main/res/values,main/res/values-en}/strings.xml`, `app-tv/src/test/.../{services/*,ManifestJacredServersTest.kt,ui/settings/*,SearchServerSettingsTest.kt}`, `docs/{32-search-plan.md,10-roadmap.md,11-decisions.md}`, `docs/agents/shared-components.md`, `docs/reviews/SERVICES-MANIFEST-201B.md`.