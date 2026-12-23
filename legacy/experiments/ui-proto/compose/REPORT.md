# Compose-прототип UI (задача 194): отчёт

Ветка: `proto-compose` (без префикса аккаунта, см. executor §7).
Дата прогонов: 2026-12-18. Эмулятор: `tv34` (Android TV x86, API 34), серийный `emulator-5554`.
Пакет: `app.plasmatv.proto.compose`, активность `.MainActivity`. baseUrl: `http://10.0.2.2:8765/`.

## 1. Что сделано

Standalone-проект `experiments/ui-proto/compose/` (вне корневого `settings.gradle.kts`), пакет `app.plasmatv.proto.compose`.
Версии скопированы из `gradle/libs.versions.toml` (kotlin 2.4.21, composeBom 2026.09.00, tv-material 1.1.0, media3 1.11.1, coil 3.6.3), токены — из `ui/design/.../Tokens.kt` (копия `ProtoTokens.kt`), без зависимости от основных модулей.

Экраны по CONTRACT §3:
- **Home**: рельс слева (80/260 dp + scrim), герой с кроссфейдом 250 мс после dwell 250 мс, 8 рядов × 40 постеров (150×225 dp, зазор 16 dp), фокус — масштаб 1.1/150 мс + 3 dp белое кольцо + тень, виртуализация Lazy, Coil 3 (память+диск по умолчанию, декодирование в размере показа), скелетон-шимер + появление за 150 мс, иконки — векторные drawables из путей fixture SVG.
- **Details**: полноэкранный фон + scrim, название/год/рейтинг/полное описание, кнопки «Смотреть»/«Трейлер»/«В избранное», фокус стартует на «Смотреть».
- **Player**: Media3 ExoPlayer + `PlayerView` (`useController=false`, нативная SurfaceView), Compose-оверлей поверх (верхний градиент+название, нижняя панель прогресс/время/4 кнопки, панель 2 фейковых дорожек), оверлей на любую клавишу, скрытие через 4 с, OK=play/pause, L/R=±10 с при фокусе на прогрессе, Back→details с фокусом на «Смотреть».

Маркеры `Log.i("UIPROTO")`: `READY home`, `FOCUS <itemId>`, `READY details <itemId>`, `READY player`, `BACK home <itemId>`.
Фокус — реальный Compose-фокус: `focusRestorer` на ряд, `requestFocus` после кадра с подтверждением через `focusedItemId`, `onFocusChanged` до фокус-цели в цепочке модификаторов (раздел 4 п.2), FOCUS-маркер через `withFrameNanos` на кадре отрисовки кольца.

## 2. Команды и коды выхода

| Команда | Код выхода | Время |
| --- | --- | --- |
| `./gradlew assembleDebug` (в `compose/`) | 0 | ~1–5 с |
| `./gradlew assembleRelease` (R8, подпись Android Debug) | 0 | 22–31 с |
| `python3 fixture/gen.py` (синтетический режим) | 0 | 22 с |
| `python3 fixture/serve.py --port 8765` | работает | — |
| `python3 measure/measure.py --runs 2 --warm-runs 1 --out results/2026-12-18-tv34-compose/` | 0 | ~9 мин |
| `python3 tools/check-privacy.py` | 0 (0 находок) | — |

APK релизный: `build/outputs/apk/release/ui-proto-compose-release.apk` (4.18 МБ), ABI `armeabi-v7a` + `arm64-v8a` + `x86` (проверено `unzip -l`), подпись V2 Android Debug (`apksigner verify`).

## 3. Результаты замера (`results/2026-12-18-tv34-compose/`)

`notAvailable` пуст — все измерения получены. `clockOffsetMs=-161`.

Замер повторён после `git merge main` (фиксы `measure.py`, коммит 26bdb28d: KEY-маркер логируется до `input keyevent`, разбор слоёв Android 36); финальный прогон — с реальным Compose-фокусом (фикс порядка модификаторов, раздел 4).

### Холодный/тёплый старт (CONTRACT §2/§5.2)

| Прогон | TotalTime (мс) | READY home от запуска (мс) |
| --- | --- | --- |
| cold-1 (pm clear) | 273 | 830 |
| cold-2 (pm clear) | 267 | 848 |
| warm-1 (кеш сохранён) | 255 | 740 |

### Память (PSS, KB)

| Точка | totalPssKb |
| --- | --- |
| afterReady | 55 870 |
| afterScroll | 75 199 |
| player | 118 796 |
| leak cycle1 | 120 642 |
| leak cycle10 | 103 111 |
| leak cycle20 | 106 079 |

20 циклов home→details→player→back→back: PSS в пределах 103–121 МБ, устойчивого тренда утечки нет.

### Скролл-сценарий (93 клавиш)

- Кадры (SurfaceFlinger --latency, слой окна приложения): 127 кадров, p50 16.7 мс, p95 17.1 мс.
- Key→FOCUS латентность (реальный фокус): 93 пары, p50 55 мс, p95 60 мс (бюджет CONTRACT ≤100 мс p95 — пройден).
- Perfetto-трейсы непустые: scroll 445 248 байт, player 261 005 байт.

### Плеер

- READY details 38 мс, READY player 491 мс от первого ENTER.
- Оверлей: 15 клавиш за 30 с.
- Кадры (gfxinfo): 191 кадров, jank 33, p50 8 мс, p95 20 мс, p99 133 мс (п99 над бюджетом 33.3 мс — см. раздел 5).

## 4. Отклонения от CONTRACT (документируются явно)

1. **Синтетическая фикстура.** `PLASMA_LIVE_TMDB_KEY` не задан, `gen.py` работает в synthetic-режиме (градиентные JPEG). CONTRACT §2: synthetic «только для смоук-тестов, не для замеров»; задание явно предписывает synthetic-fallback. Замер выполнен на синтетике — числа не сравнимы с TMDB-прогоном.
2. **Порядок модификаторов фокуса (исправлено в ходе задачи).** Изначальная цепочка `focusRequester → focusable → onFocusChanged` не давала колбэка `onFocusChanged`: наблюдатель смотрит на фокус-цель, идущую после него в цепочке, и при таком порядке наблюдает детей узла без цели. Исправлено на `onFocusChanged → focusRequester → focusable` (проверено минимальным тестом: `focused=true` приходит). Фокус — реальный Compose-фокус (`focusRestorer` на ряд, `requestFocus` после кадра с подтверждением через `focusedItemId`), FOCUS-маркер — `onFocusChanged` + `withFrameNanos` на кадре отрисовки кольца (§4).
3. **Виртуализация по умолчанию.** Compose 1.12 не имеет параметра `beyondViewportPageCount` у LazyColumn/LazyRow (проверено javap); использовано окно виртуализации по умолчанию (видимое + страница вперёд), что близко к «видимое + один экран вперёд».
4. **ABI-суперсет.** Собрано `armeabi-v7a` + `arm64-v8a` + `x86` (x86 нужен для x86-эмулятора); CONTRACT §4 требует v7a+arm64 — здесь надмножество.
5. **Иконки.** Векторные drawables, сконвертированные из путей fixture SVG (coil-svg не в Gradle-кэше; `currentColor`-stroke рискован с AndroidSVG) — задание допускает этот вариант.

## 5. Не проверено

- Физические ТВ (A02), HDR/DV/AFR, аппаратное декодирование — «→ A02, не проверено».
- Пиксельная точность против макетов (CONTRACT §3 не требует).
- p99 кадра плеера 133 мс над бюджетом 33.3 мс — на x86-эмуляторе с программным рендером видео; не переносится на HW.

## 6. Версии инструментов

JDK 21.0.13; Gradle 9.9.1; AGP 9.5.1 (встроенный Kotlin, KGP `apply false` — так корень закрепляет 2.4.21); Kotlin 2.4.21; Compose BOM 2026.09.00 (Compose 1.12.1); tv-material 1.1.0; Media3 1.11.1; Coil 3.6.3; Python 3.14; эмулятор tv34 = Android TV x86 API 34.

## 7. Изменённые файлы

`experiments/ui-proto/compose/` — весь standalone-проект (build.gradle.kts, settings.gradle.kts, gradle-wrapper, proguard-rules.pro, AndroidManifest.xml, res/, src/main/kotlin/.../ProtoTokens.kt, ProtoLog.kt, Fixture.kt, ProtoAppState.kt, MainActivity.kt, ProtoApp.kt, components/ShimmerBox.kt, screens/{HomeScreen,DetailsScreen,PlayerScreen}.kt) и `experiments/ui-proto/results/2026-12-18-tv34-compose/`.

## 8. Визуальные эффекты CONTRACT §3 (задача 196, 2026-12-19)

Owner видел прототипы на ТВ: не хватало полноэкранного backdrop, скримов,
полупрозрачности и теней. CONTRACT §3 (коммит 1e8fb0f4 и следующий) — эффекты
обязательны; значения — из инлайн-стилей `docs/design/design/screens/home.html`,
`details-movie.html`, `player.html` и `home-menu-open.html`, масштаб px÷2 (ДС 18 §2).
Все значения вынесены в `ProtoTokens.kt` (`ProtoScrim`, `ProtoSize`, `ProtoMotion`).

| # | Эффект CONTRACT §3 | Где в коде (compose/) |
| --- | --- | --- |
| 1 | Backdrop FULL-BLEED за всем экраном (за рельсом и рядами), прижат к правому краю ~800×380 dp | `HomeScreen.kt` `HeroBackdrop` (Box `align(TopEnd)`, `ProtoSize.HeroBackdropWidth/Height`), не коробочная карточка |
| 2 | Левый горизонтальный скрим `90deg #0A0A0F 0px, EB 760px, 99 1180px, 00 1600px` → dp 0/380/590/800 | `HomeScreen.kt` (после backdrop), `Brush.horizontalGradient` + `ProtoScrim.H*` |
| 3 | Нижний вертикальный скрим `180deg 00 380px → #0A0A0F 760px` → dp 190/380 | `HomeScreen.kt`, `Brush.verticalGradient` |
| 4 | Виньетка рельса `90deg D9 0px, 8C 110px, 00 260px` → dp 0/55/130 | `HomeScreen.kt` (закрытый рельс), `ProtoScrim.Rail*`; рельс — `background: transparent` как в макете |
| 5 | Полноэкранное затемнение при раскрытом рельсе (макет `home-menu-open.html`: F2 400px, B3 640px, 66 1000px, 40 100% → dp 0/200/320/500/960) | `HomeScreen.kt`, ветка `menuOpen`, `ProtoScrim.Menu*` |
| 6 | Ряды перекрывают нижнюю часть backdrop-зоны (полупрозрачная композиция), заголовки рядов не обрезаны | `ProtoSize.RowsTop = 270.dp`, LazyColumn `padding(top)`; заголовок+карточка 531 < 540 — подписи видны |
| 7 | Нижний градиент под подписью карточки `180deg 00 0% → E6 100%` | `HomeScreen.kt` `PosterCard`: слой 55% высоты + `ProtoScrim.CaptionEnd`, подпись `ProtoColors.CaptionText` |
| 8 | Фокус карточки: тень `0 16px 48px rgba(0,0,0,.6)` (эквивалентный elevation 16 dp, чёрный 60%) + масштаб 1.1 | `PosterCard` `.shadow(...)` + `.graphicsLayer { scaleX/Y = 1.1 }` |
| 9 | Кроссфейд героя — альфа-смешение двух полных слоёв, скримы сверху | `HeroBackdrop` (`animateFloatAsState` 250 мс после dwell 250 мс), слои скримов рисуются после backdrop |
| 10 | Кольцо фокуса карточки 3 dp белое | без изменения (`ProtoSize.FocusRingWidth`) |
| 11 | Details: backdrop прижат к правому краю 680 dp × весь экран | `DetailsScreen.kt` (макет: 1360×1080 px → 680×540 dp) |
| 12 | Details: левый горизонтальный скрим (как на главной) | `DetailsScreen.kt`, тот же градиент `ProtoScrim.H*` |
| 13 | Details: вертикальный скрим `00 560px → #0A0A0F 1080px` → dp 280/540 | `DetailsScreen.kt` |
| 14 | Details: виньетка рельса 130 dp (макет имеет её тоже, z4) | `DetailsScreen.kt`, `ProtoScrim.Rail*` |
| 15 | Details: фокус кнопки — тень `0 16px 48px rgba(0,0,0,.6)` + масштаб 1.04 | `DetailsButton` `.shadow` + `.graphicsLayer` |
| 16 | Player: верхний градиент 130 dp `#0A0A0FCC 0% → 00 100%` | `PlayerScreen.kt` `PlayerOverlay`, `ProtoScrim.PlayerTop` |
| 17 | Player: нижний градиент 170 dp `00 0% → B3 60% → E6 100%` поверх видео | `PlayerScreen.kt`, фиксированный слой 170 dp + `ProtoScrim.PlayerBottom*` |
| 18 | Player: кнопка play — масштаб 1.08 + тень `0 12px 32px rgba(0,0,0,.5)` → elevation 8 dp, чёрный 50% | `OverlayButton(primary = true)` |
| 19 | Player: фокус кнопки оверлея — масштаб 1.08 | `OverlayButton` `.graphicsLayer` |

### 8.1 Гейт-пара (CONTRACT §3 «Visual gate»)

Макет отрендерен headless-браузером по ДС 18 §9, кадр прототипа — эмулятор
`tv34` (1920×1080), после READY home / READY details:

```sh
google-chrome-stable --headless --disable-gpu --no-sandbox --hide-scrollbars \
  --window-size=1920,1080 --screenshot=experiments/ui-proto/results/visual/mockup-home.png \
  docs/design/design/screens/home.html
adb exec-out screencap -p > experiments/ui-proto/results/visual/compose-home.png
```

Пары: `results/visual/mockup-home.png` + `compose-home.png`, `mockup-details.png` +
`compose-details.png` (все 1920×1080).

### 8.2 Что выявлено кадрами гейт-пары (эмулятор tv34)

1. **`border(width = 0.dp)` рисует волосяную линию.** В Compose 1.12.1 свёрнутый
   рельс и расфокусированные карточки получали тонкий белый контур (видно до правки:
   кружки на всех иконках рельса, обводки всех карточек). Правка: кольцо/тень
   навешиваются только на фокусе через условный `.then(...)` (рельс, карточки,
   кнопки деталей, кнопки плеера, прогресс-бар).
2. **Синтетический постер печатает название** (`fixture/gen.py` `_art(..., with_text=True)`):
   серая строка под белой подписью карточки — артефакт фикстуры, не эффект прототипа.
   Подпись прототипа — белый текст поверх градиентного скрима (эффект №7 таблицы).
3. **Ручной ввод клавиш:** `MainActivity` маршрутизирует `KEYCODE_ENTER` (66), не
   `DPAD_CENTER` (23); кадры гейт-пары и смоук-прогон отправляют keyevent 66, как
   `measure.py` (`KEY_ENTER = 66`).

### 8.3 Смоук после эффектов (`results/2026-12-19-tv34-compose-visual-smoke/`, 2026-12-19)

`measure.py --runs 1` на tv34, synthetic-фикстура: маркеры полны (`READY home`
в cold/warm/scroll, `READY details` 49 мс, `READY player` 499 мс, оверлей 15
клавиш, 93 пары ключ→FOCUS). `notAvailable` пуст.

- Cold-1: TotalTime 264 мс, READY 788 мс; warm-1: 283 / 814 мс.
- Скролл: кадры p50 17.0 мс, p95 33.1 мс (бюджет 33.3); ключ→FOCUS p50 67 мс,
  p95 87 мс (бюджет ≤100 мс).
- Плеер: кадры p50 9 мс, p95 16 мс, p99 150 мс (п99 над бюджетом — как и до
  эффектов, программный рендер видео на x86-эмуляторе).
- Память: после READY 55 856 KB, после скролла 66 028 KB, плеер 122 867 KB;
  циклы утечки 127 940 / 111 578 / 118 700 KB — без тренда.
- `python3 tools/check-privacy.py`: 0 находок, exit 0.

Эффекты CONTRACT §3 не «оптимизированы»: все слои рисуются на каждом кадре
(compositing-стоимость — предмет замера).
