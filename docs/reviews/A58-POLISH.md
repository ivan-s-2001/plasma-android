# A58-POLISH — доводка ленивой главной

Дата: 2026-12-15. Ветка `a58-polish` (база — `main` `1cbff883`).

## Что сделано

### 1. Сверка главной с макетами (`18-design-system.md` §7.3, §7.7, §8.1)

Сравнены `HomeScreen.kt`, `RowTail.kt`, `MediaRow.kt`, `Skeleton.kt`, `MediaArtworkCard.kt`, `Tokens.kt` с макетами `docs/design/design/screens/home.html`, `home-row-loading-more.html`, `home-row-more-error.html` (допуск ±4 dp):

| Элемент | Макет / ДС | Реализация | Расхождение |
| --- | --- | --- | --- |
| Hero | `x = 112 dp`, `y = 64 dp`, ширина `520 dp`, высота зоны `300 dp`, backdrop справа `360 dp` | `PlasmaSpace.ContentStart` (112 dp), `x16` (64 dp), `HeroTextWidth` (520 dp), `HeroHeight` (300 dp), `ArtworkHeight` (360 dp) | 0 dp (исправлена передача `language` в `item.metaLine(...)` в `HomeBannerText`) |
| Первый и второй ряды | Заголовок 1-го ряда `y = 300 dp`, карточки `y = 336 dp` (`112 × 168 dp`, шаг `12 dp`), заголовок 2-го ряда `y = 520 dp` | `HeroHeight = 300 dp`, `MediaRow` `top/bottom = 12 dp`, `RowGap + FocusOutset = 8 + 4 = 12 dp`, `LazyColumn` `spacedBy(4 dp)` → 2-й заголовок на `520 dp` | 0 dp |
| Хвост догрузки (`home-row-loading-more.html`) | 3 статичные плитки `112 × 168 dp`, радиус `12 dp`, `surface2`, шаг `12 dp` | `rowSkeletonTail()` в `RowTail.kt`: 3 × `SkeletonBox(PosterWidth, PosterHeight)` с `padding(end = FocusOutset)` | 0 dp |
| Хвост ошибки (`home-row-more-error.html`) | Плитка `112 × 168 dp`, радиус `12 dp`, рамка фокуса `outset 5 dp`, иконка `sync` `20 dp`, подписи `Не удалось загрузить` / `Повторить` | `RowRetryTile` в `RowTail.kt` поверх `ContentCard`: `112 × 168 dp`, `PlayerIcon` (`20 dp`), `bodySmall` / `labelSmall` | 0 dp |

Отдельных расхождений геометрии > 4 dp между реализацией главной и макетами не обнаружено; поведение A58 (ленивые ряды, опережение 2 ряда, не более 3 запросов в полёте, отмена при уходе, дисковый кеш `HomePageCache`) сохранено без изменений.

### 2. Язык профиля на карточках

Найдены и исправлены места, где карточки и подписи могли оставаться на прежнем языке после смены языка профиля:

1. **`HomeBannerText` (`app-tv/.../ui/home/HomeScreen.kt`)**: в `item.metaLine(...)` передан `language = LocalUiLanguage.current`.
2. **`RecommendationsRepository` (`app-tv/.../data/recommendations/RecommendationsRepository.kt`)**: при старте из локального хранилища `stored` публикуется в `_latest`, только если `stored.signature` заканчивается на `|${initialSettings.language}` — исключён показ сохранённых рекомендаций прежнего языка при перезапуске после смены языка.
3. **`FavoritesViewModel` (`app-tv/.../ui/favorites/FavoritesScreen.kt`)**:
   - `items` предпочитает `details[e.summary.id]?.summary` (в текущем языке профиля) поверх закешированного `e.summary`, сохраняя fallback на `e` оффлайн или во время загрузки;
   - `init` запрашивает `loadDetails` для всех закладок (включая фильмы с `e.cached == true`, которые раньше не обновлялись при смене языка), с проверкой `lastConfig == config` перед записью в `_details`.
4. **`HistoryViewModel` и `HistoryScreen` (`app-tv/.../ui/history/HistoryScreen.kt`)**:
   - `LaunchedEffect(entry.media, summary == null)` повторно запрашивает сводку после очистки `_summaries` при смене языка (раньше ключ `entry.media` не срабатывал повторно);
   - `loadSummary` использует каталог текущей конфигурации и проверяет `lastConfig == config`;
   - подпись карточки (`С1 Э2` / `Фильм` / `Сериал`) переведена на `ProfileText` (`home_episode_number`, `home_type_movie`, `home_type_series`).

Тест: добавлен `stored recommendations of another language are not published on start` в `RecommendationsLanguageSwitchTest.kt`.

## Что проверено и чем

- **Юнит-тесты и lint (JVM, 2026-12-15):**
  - `./gradlew :app-tv:testDebugUnitTest --tests "app.plasmatv.tv.data.recommendations.RecommendationsLanguageSwitchTest"` → `BUILD SUCCESSFUL in 4s`, код выхода 0.
  - `./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug` → `BUILD SUCCESSFUL` (запущено после финальной правки).
- **Сборка APK (2026-12-15):**
  - `./gradlew :app-tv:assembleDebug` → `BUILD SUCCESSFUL in 22s`, код выхода 0.
- **Эмулятор `tv34` (`emulator-5554`, headless, 2026-12-15):**
  - Главная на русском (`02-home.png`, `03-home-expanded.png`): hero с рейтингом, ряды «Рекомендуем вам» и «В тренде за неделю», второй ряд выглядывает снизу на `y ≈ 520 dp`, карточки с рамкой фокуса.
  - Переключение языка профиля на `English` в Настройках → «Интерфейс» → «Язык интерфейса» (`05b-lang-sheet.png`) и возврат на главную (`06-home-en.png`): hero (`Swapped`, `Movie · Adventure, Animation · 2026`), постеры и заголовки рядов (`Recommended for you`, `Trending this week`) на английском языке.
  - Эмулятор остановлен (`adb -s emulator-5554 emu kill`) после завершения проверки; физический ТВ (`<адрес ТВ>:5555`) не использовался.

## Что НЕ проверено

- Скриншот эмулятора в состоянии `home-row-loading-more.html` (скелет-хвост при активной подгрузке) и `home-row-more-error.html` (плитка `RowRetryTile` при оффлайне на второй странице): на `tv34` прокрутка вправо в «В тренде за неделю» подгрузила страницы без ошибки (`svc wifi disable` и `cmd connectivity airplane-mode enable` не отключили `eth0` эмулятора). Геометрия `rowSkeletonTail` и `RowRetryTile` сверена по коду и токенам с макетами (расхождение 0 dp).
- Экраны «Избранное» и «История» после смены языка на `tv34` не открывались (проверены по коду и сборкой/lint).
- Производительность кадров (`>33 мс`), GPU, PSS и читаемость с дивана → A02, не проверено.

## Версии

JDK 21, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1, Android emulator 37.2.13.0 (`tv34`, API 34).

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/favorites/FavoritesScreen.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/history/HistoryScreen.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsLanguageSwitchTest.kt`
- `docs/reviews/A58-POLISH.md`
