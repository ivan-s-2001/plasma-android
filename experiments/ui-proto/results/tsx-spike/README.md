# TSX-SPIKE-4 (задача 199f): DOM-вариант `tsxweb` — сгенерированный Home как веб-приложение

Дата: 2026-12-19. Область: `docs/research/tsx-ui-compiler-2026-12.md` §8.3 (DOM-цель).
Цель: тот же `experiments/ui-proto/tsx/Home.tsx`, скомпилированный `--target dom`, работает как
веб-приложение (флейвор `tsxweb`, пакет `app.plasmatv.proto.tsxweb` — рукописный веб-прототип НЕ
заменён) и визуально совпадает с ручным Compose-референсом и сгенерированным Compose-tsx.
`Home.tsx`: строк не изменено (цель 0) — все правки в эмиттерах/примитивах и веб-обвязке.

## Что сделано

1. **Генерация в веб-сборке** (`experiments/ui-proto/web`): `pnpm build:tsx` гонит CLI-компилятор
   (`--target dom`) в `build/tsx` (`Home.generated.tsx`, `HomePort.generated.ts`,
   `tokens.generated.css`) и собирает `dist-tsx` через `vite build --mode tsx` с алиасами на
   `build/tsx`. Обычный режим (`pnpm build`) алиасит на шимы (`HomeShim.tsx`, `HomePortShim.ts`) —
   рукописный дом не тронут. `app.tsx` — гейт `TSX_MODE`; `src/tsx/HomeEntry.tsx` — DOM-хост
   (снимок/секция/действия, фокус-эффект, READY/FOCUS маркеры). `tsconfig.tsx.json` для типизации
   сгенерированного вывода; `web/.gitignore` скрывает `dist-tsx/` и `build/`.
2. **Android-оболочка** (`web/android/build.gradle.kts`): flavor-измерение `proto` — `web`
   (`app.plasmatv.proto.web`) и `tsxweb` (`app.plasmatv.proto.tsxweb`); стейджинг ассетов по
   флавору (`../dist` против `../dist-tsx`) через `androidComponents.onVariants`; activity-класс
   общий (namespace `app.plasmatv.proto.web`). Оба release-APK собраны и установлены.
3. **Эмиттер/примитивы** (`tools/tsx-ui-compiler/src/emit-dom.ts`, `src/frontend.ts`): см. таблицу
   исправлений ниже; золотые перегенерированы (`UPDATE_GOLDEN=1 pnpm test`, 15/15).

### Исправления эмиттера/примитивов (по ходу отладки на эмуляторе)

| # | Симптом на `tsxweb` | Причина | Правка |
| --- | --- | --- | --- |
| 1 | Hero-текст тёмный под скримам | `styles.css` грузится раньше и ставит `.hero-scrim-*{z-index:1}`; сгенерированный герой-текст без z-index ложится под скримы | явный z-index-слой `[data-zone="home"] > …` в сгенерированном CSS (backdrop 0, скримы 1, герой/ряды 2, рельс 4–5) |
| 2 | Ряды схлопнулись (row-wrap 20 px), карточки накладываются | `styles.css` ставит `.row-title`/`.row-cards` в `position:absolute` (свой лэйаут веб-прототипа); сгенерированное дерево — flex-поток | `.row-title{position:static}`, `.row-cards{position:relative;left:0;top:0}` — сброс унаследованных смещений |
| 3 | Заголовок ряда обрезан сверху вьюпорта | `scrollIntoView({block:'start'})` перекручивает вьюпорт и уводит строку за верхнюю границу (overflow режет) | хост: прямой `vp.scrollTop = rowEl.offsetTop` (семантика `scrollToItem(focusRow)`) |
| 4 | Литерал `/*px:16*/` рендерится как текст | тело слота `For` рендерилось с `root=true` (голый комментарий в JSX-деталях) | тело слота — `root=false` (`{/*…*/}`) |
| 5 | Hero не обновляется при смене фокуса | `const snapshot = p.snapshot()` читается один раз и устаревает | реактивный `readySnap = createMemo(… сужение до готового варианта)`; поля ready-контента через `readySnap()!` |
| 6 | Жёлтый контур фокуса вместо белого кольца | браузерный `outline` у `<button>` дублирует кольцо макета | `.card{outline:none}` (кольцо — `box-shadow .card.focused`) |
| 7 | line-height типографики не применялись | проверки сравнивали CSS-класс (`'hero-title'`) с ключом токена (`'heroTitle'`) | сравнение по имени поля токена |

Плюс ранее сделанное в 199e-границе DOM-эмиттера: `frontend.ts` — числовые пропсы принимают
выражения (`scrollTo`); `lazyList` y-ось — токен `top` + `data-row-index` + `data-scroll-to`;
`HeroBackdrop` — реальный кроссфейд (dwell/crossfade/fade из токенов); `NavRail` — векторные
иконки; `Image` — скелетон/fade по `onLoad`; CSS-классы типографики из полей токенов;
`createEffect` (2 аргумента в Solid 2); индекс `For` — аксессор (`rowIndex()`).

## Проверки 199f (2026-12-19, эмулятор `tv36x64`, `serve.py` :8765, `--es baseUrl http://10.0.2.2:8765/`)

| Проверка | Команда | Результат |
| --- | --- | --- |
| Тесты компилятора | `pnpm --dir tools/tsx-ui-compiler test` | exit 0, 15/15, ~1.0 s |
| Типизация веба (оба режима) | `pnpm typecheck`, `pnpm typecheck:tsx` | exit 0 |
| Сборка веба (оба варианта) | `pnpm build`, `pnpm build:tsx` | exit 0 |
| Сборка Compose (оба flavors) | `experiments/ui-proto/compose/gradlew -p experiments/ui-proto/compose assembleReferenceRelease assembleTsxRelease` | exit 0, BUILD SUCCESSFUL |
| Сборка APK веба (оба flavors) | `web/android/gradlew assembleWebRelease assembleTsxwebRelease` | exit 0; `aapt2 dump packagename` → `…proto.web` / `…proto.tsxweb` |
| Маркеры UIPROTO | `am start` + `input keyevent` (22/20) | READY home в обоих веб-вариантах; FOCUS идентично: r0i0 → (3×RIGHT+2×DOWN) r0i1→r0i2→r0i3→r1i0→r2i0 |
| Пиксельный дифф web-tsx против Compose-reference | Pillow `ImageChops.difference` | home-focused: mean 6.4/255, доля >16 = 3.84%; nav-3R-2D: mean 19.7/255, доля >16 = 25.2% |
| Приватность | `python3 tools/check-privacy.py` | exit 0, 0 находок |

### Скриншоты 199f

- `raw/web-home-focused.png`, `raw/webtsx-home-focused.png`, `raw/webtsx-nav-3R-2D.png` — веб-варианты.
- `side-by-side-home-199f.png` — reference (ручной Compose) | tsx (сгенерированный Compose) | web-tsx (сгенерированный DOM); `side-by-side-nav-199f.png` — то же для навигации. Подписи композита — DejaVu Sans (дефолтный шрифт PIL не рисует кириллицу).

### Честные остатки 199f

- **Шрифт/сглаживание**: WebView рендерит Inter, Compose — Roboto; края текста расходятся
  (дом >16 = 3.84% — в основном типографика/AA). Это ожидаемое WebView-vs-Compose различие, не 0.
- **Ресемплинг постеров**: WebView декодирует/масштабирует постеры иначе, чем Compose; область
  карточек даёт основную долю диффа в навигации (>16 = 25.2%, сконцентрирована в зоне карточек).
- **Вертикальный сдвиг ~15 px** заголовков героя/ряда — накопление line-height (Inter против
  метрик Roboto); виден в дифф-карте как «двойной» текст.
- **Известное расхождение веб-reference против Compose-reference** (заголовок ряда 18px/600 против
  16sp/400, рельс 48px+логотип против 40px без логотипа, радиус карточки 12 против 8 dp) — цель
  диффа — Compose-reference; веб-рукописный прототип сам по себе не паритет с Compose.
- **Эмулятор**: периодические сегфолты GPU-движка (gfxstream, `tile memory limits exceeded`);
  перезапуск с `-no-snapshot-load`; не связан с кодом прототипа. Аппаратный ТВ — вне объёма.

---

# TSX-SPIKE-3 (задача 199e): паритет раскладки tsx против reference

Дата: 2026-12-19. Область: `docs/research/tsx-ui-compiler-2026-12.md` §8.2 (строго; §8.3 не выполнялся).
Цель: flavor `tsx` выглядит идентично ручному `reference` (раскладка, типографика, скримы,
подпись карточки, начальный фокус, ±4 dp) — исправлением диалекта TSX и эмиттеров, не сгенерированного вывода.
Ниже — отчёт 199e; разделы 199d (TSX-SPIKE-2) сохранены как история, их список различий
закрыт по пунктам в таблице статуса 199e.

## Задача 199e: что сделано

1. **Диалект** (`experiments/ui-proto/tsx/tokens.json`, `tools/tsx-ui-compiler/src/schema.ts`,
   `src/frontend.ts`): типизированные пропсы — Column `align/width/paddingStart/paddingTop`,
   LazyColumn `paddingTop/paddingStart/paddingBottom/gap/scrollTo`, LazyRow `gap/paddingEnd`,
   Text `align/padding`, Backdrop `dwell/crossfade`, Scrim `visible` (булево выражение);
   токены типографики несут явные `fontSize/fontWeight/color/cssColor/textAlign`.
   Счёт диалекта: 13 примитивов, 48 пропсов (до 199e — 13/31).
2. **Эмиттеры** (`src/emit-kotlin.ts`, `src/emit-dom.ts`): Kotlin — явные `fontSize=.sp`,
   `fontWeight`, `color` из токенов; размещение/ширина/отступы слотов; отступы и зазор списков;
   `scrollTo` → `rememberLazyListState` + `scrollToItem`; `HeroBackdrop` — dwell 250 мс +
   кроссфейд 250 мс (два слоя, альфа-смешение, ожидание декодирования ≤3 с); `NavRail` —
   кольцо/заливка только на реальном фокусе, регистрация целей в `TsxFocusRegistry`.
   DOM — классы размещения, inline-стили с `var(…)`, `<Show when={visible}>`, CSS-классы
   типографики из полей токенов, `data-hero-dwell/crossfade`, `data-scroll-to`.
3. **Прототип** (`experiments/ui-proto/tsx/Home.tsx`, `home.ui.json`,
   `compose/src/tsx/…/TsxHomeBindings.kt`, `compose/src/main/…/MainActivity.kt`, `HomeEntry.kt`):
   раскладка из токенов (герой 112/64 dp, ширина 520; ряды top 270, left 112, bottom 32,
   зазор 32; подпись карточки BottomCenter + 8 dp); `menuOpen` и `focusRow` в снимке;
   клавиши дома объединены через `ProtoAppState.handleKey` (спец-случай `MainActivity` для tsx
   удалён, `buildConfig` больше не включается); фокус по ID с ограниченным повтором,
   READY home = фокус r0i0 + декодирование всех постеров первой строки (реестр).
   `Home.tsx`: 73 → 80 строк.
4. **Фикстура/золотые** (`tools/tsx-ui-compiler/test/`): `Fixture.tsx` покрывает новые пропсы
   на обоих целевых отображениях; золотые перегенерированы.

### Статус по различиям (список 199d)

| # | Различие 199d | Статус 199e |
| --- | --- | --- |
| 1 | Позиция hero-текста | исправлено — Column `align/width/padding` из токенов |
| 2 | Типографика героя/рядов/карточек | исправлено — явные поля токенов типографики |
| 3 | Подпись карточки | исправлено — Text `align=bottomCenter` + `padding` |
| 4 | Виньетка рельса / затемнение меню | исправлено — Scrim `visible` (`menuOpen` / `!menuOpen`) |
| 5 | Кольцо рельса на выбранной секции | исправлено — кольцо только на реальном фокусе |
| 6 | Кроссфейд героя | исправлено — dwell + кроссфейд в `HeroBackdrop` |
| 7 | Определение READY home | исправлено — фокус r0i0 + постеры строки 0 через реестр |
| 8 | Навигация DOWN (фокус-поиск) | исправлено — общий `ProtoAppState` + `scrollTo` + фокус по ID |
| 9 | Поведение рельса (`clickable`) | исправлено — фокус-механика через реестр, `menuOpen` в снимке |

### Проверки 199e (2026-12-19)

| Проверка | Команда | Результат |
| --- | --- | --- |
| Тесты компилятора | `pnpm --dir tools/tsx-ui-compiler test` | exit 0, 15/15, ~0.9 s |
| Сборка обоих flavors | `experiments/ui-proto/compose/gradlew -p experiments/ui-proto/compose assembleReferenceRelease assembleTsxRelease` | exit 0, BUILD SUCCESSFUL in 1m 10s |
| Повторный прогон tsx | та же команда, только `assembleTsxRelease` | exit 0; 51/53 UP-TO-DATE (остальное NO-SOURCE/report/lintVital) |
| Повторный прогон reference | та же команда, только `assembleReferenceRelease` | exit 0; 47/49 UP-TO-DATE |
| Эмулятор `tv36x64` | скрипт захвата: `serve.py` :8765, `am start --es baseUrl http://10.0.2.2:8765/` | READY=1 в обоих flavors; FOCUS r0i1→r0i2→r0i3→r1i0→r2i0 идентично |
| Пиксельный дифф tsx против reference | Pillow `ImageChops.difference` | home-focused: mean 0.00/255, доля >16 = 0.0000%; nav-3R-2D: mean 0.00/255, доля >16 = 0.0000% |
| Приватность | `python3 tools/check-privacy.py` | exit 0, 0 находок |

### Скриншоты 199e

- `raw/reference-home-focused.png`, `raw/tsx-home-focused.png`, `raw/reference-nav-3R-2D.png`,
  `raw/tsx-nav-3R-2D.png` — оба состояния, оба flavors (1920×1080).
- `raw/diff-home-focused.png`, `raw/diff-nav-3R-2D.png` — усиленный (×4) дифф: пустые (0 различий).
- `side-by-side-home.png` — макет | reference | tsx; `side-by-side-nav.png` — reference | tsx.

### Честные остатки 199e

- DOM-хост: dwell/crossfade переданы `data-hero-*`-атрибутами (веб-кроссфейд не реализован,
  §8.3 не выполнялся); прокрутка — `data-scroll-to`-атрибут без эмуляции скролла.
- READY в tsx не отслеживает состояние ошибок картинок (ожидание ≤120 кадров, затем маркер);
  reference ждёт всех Success — при сбое фикстуры READY не логируется ни там, ни там, но путь ожидания различается.
- Раскрытие меню рельса на эмуляторе не проверялось (спецификация 8.2 — только дом и навигация).
- Физический ТВ и аппаратные пункты — вне объёма (§8.2).

---

# TSX-SPIKE-2 (задача 199d): flavors reference/tsx в прототипе Compose

Дата: 2026-12-19. Область: `docs/research/tsx-ui-compiler-2026-12.md` §8.2 (строго; §8.3 не выполнялся, измерений нет).
Цель: сгенерированное из `experiments/ui-proto/tsx/Home.tsx` Kotlin-дерево работает в flavor `tsx`
с тем же фикстур-сервером, что и ручной `reference`; скриншоты обоих flavors против макета.

## Что сделано

1. **Flavors** (`compose/build.gradle.kts`): dimension `ui`, `reference` (applicationId
   `app.plasmatv.proto.compose` из defaultConfig) и `tsx` (`app.plasmatv.proto.tsx`); namespace
   `app.plasmatv.proto.compose` и activity `.MainActivity` общие.
2. **Генерация**: плагин `com.github.node-gradle.node` 7.1.0 (Node 24.15.0, pnpm 12.5.1,
   `nodeProjectDir = tools/tsx-ui-compiler`); задачи `installTsxCompiler` (pnpm install
   --frozen-lockfile) и `generateTsxHome` (CLI компилятора, вход — исходники компилятора и
   TSX-прототипа, выход — `build/generated/plasma-ui/tsx/kotlin`). `androidComponents.onVariants`:
   generated-каталог подключается только к варианту `tsx` (`variant.sources.kotlin?.…`,
   AGP 9.5.1 API проверен javap).
3. **Инфраструктура сборки**: плагин Node с `distBaseUrl=null` не добавляет project-репозиторий
   дистрибутива (иначе в режиме PREFER_PROJECT он вытесняет репозитории settings — проверено:
   все зависимости «Could not find»); ivy-репозиторий Node добавлен в `settings.gradle.kts`
   (образец — корневой проект). `buildFeatures.buildConfig = true` (AGP 9 не генерирует по умолчанию;
   MainActivity читает `BuildConfig.FLAVOR`).
4. **Kotlin**: `ProtoApp.kt` → диспетчер экранов; `HomeEntry` — flavor-специфичный
   (`src/reference/…` — исходная ветка задачи 194: скелетон/ошибка/ручной HomeScreen;
   `src/tsx/…` — сгенерированный `HomeScreen` + `TsxHomeBindings` (порт из ProtoAppState) +
   запрос фокуса r0i0). `MainActivity`: в `tsx` на Home клавиши D-pad идут в Compose-фокус-поиск,
   OK берёт ID сфокусированной карточки из `TsxFocusRegistry` (`openById`), BACK — finish;
   reference-поведение не изменено. `TsxFocus.kt` — в main (MainActivity ссылается в обоих flavors;
   в reference R8 удаляет неиспользуемое).
5. **Компилятор** (`tools/tsx-ui-compiler/src/emit-kotlin.ts`, минимально необходимое):
   `FocusableBox` получает фиксированный размер постера (в слоте LazyRow ширина неограничена —
   `fillMaxWidth` без размера ломает измерение) и регистрирует фокус-цель в `TsxFocusRegistry`
   (хосту нужны реальный фокус по ID навигации и ID для OK); золотые обновлены
   (`UPDATE_GOLDEN=1 pnpm test`), 15/15 тестов прошли.

## Проверки (2026-12-19)

| Проверка | Команда | Результат |
| --- | --- | --- |
| Сборка обоих flavors | `experiments/ui-proto/compose/gradlew -p experiments/ui-proto/compose assembleReferenceRelease assembleTsxRelease` | exit 0, BUILD SUCCESSFUL in 27s (после исправлений; первые прогоны падали — см. «Что исправлено по ходу») |
| Повторная сборка tsx | та же команда, `assembleTsxRelease` | exit 0, BUILD SUCCESSFUL in 1s; все задачи UP-TO-DATE, включая `installTsxCompiler` и `generateTsxHome` |
| Генерация только в tsx | `assembleReferenceRelease` после сборки tsx | `generateTsxHome`/`installTsxCompiler` в списке задач не появились (0 совпадений) |
| APK: JS-движок/исходники | `unzip -l` обоих APK | `lib/` — только `libandroidx.graphics.path.so` ×3 ABI; `assets/` — только `dexopt/baseline.prof*` и `PublicSuffixDatabase.list`; нет JS-движков, нет TS/JS-экранов, нет веб-ассетов |
| APK: WebView | `strings` на classes*.dex | `Landroid/webkit/WebView;` и `text/javascript` присутствуют **одинаково в обоих** APK — источник по `mapping/tsxRelease/mapping.txt`: `androidx.media3.ui.WebViewSubtitleOutput` (класс субтитров Media3, не используется: субтитры не грузятся); в исходниках прототипа WebView нет (`grep` — 0 совпадений) |
| APK: одинаковые R8 + ABI | `diff` списков `lib/` обоих APK | идентичны; оба — release с `isMinifyEnabled = true` |
| APK: applicationId | `aapt2 dump packagename` | tsx → `app.plasmatv.proto.tsx`; reference → `app.plasmatv.proto.compose` |
| Генерированный код не в reference | `grep` по `mapping/*/mapping.txt` | tsxRelease: 390 совпадений (HomeUi/HomePort/TsxHomeBindings/TsxFocusRegistry); referenceRelease: 0 |
| Тесты компилятора | `pnpm --dir tools/tsx-ui-compiler test` | exit 0, 15/15, ~1.0s |
| Приватность | `python3 tools/check-privacy.py` | exit 0, 0 находок, 8.6s |
| Эмулятор | `adb devices` до запуска — пусто; AVD `tv36x64` (Android 36 TV, x86_64, 1920×1080) | boot 12.3s; после задачи эмулятор остановлен (`adb emu kill`), `serve.py` остановлен, symlink `fixture/out` удалён |

Эмулятор: первый запуск упал (нет Qt-платформы wayland на дефолтном дисплее); успешный запуск —
`QT_QPA_PLATFORM=xcb DISPLAY=:1`. Фикстура: symlink на готовый `fixture/out` из основного чекаута
(реальные TMDB-арты, не перегенерировались); `serve.py` на :8765; запуск с `--es baseUrl http://10.0.2.2:8765/`.

READY home (лог UIPROTO): reference — TotalTime 286 мс, READY 16:52:40 (фокус r0i0);
tsx — TotalTime 268 мс, READY 16:53:13 (фокус r0i0). Навигация 3×RIGHT + 2×DOWN:
reference — FOCUS r0i1→r0i2→r0i3→r1i0→r2i0; tsx — r0i1→r0i2→r0i3→r1i2→r2i2.

## Скриншоты

- `raw/reference-home-focused.png`, `raw/tsx-home-focused.png` — дом, фокус r0i0 (1920×1080).
- `raw/reference-nav-3R-2D.png`, `raw/tsx-nav-3R-2D.png` — после 3×RIGHT + 2×DOWN.
- `side-by-side-home.png` — макет | reference | tsx (фокусированный дом).
- `side-by-side-nav.png` — навигация reference | tsx.

## Честные различия tsx против reference (история 199d; статус по пунктам — в таблице 199e выше)

1. **Позиция hero-текста**: сгенерированная колонка без align/padding/ширины — заголовок начинается
   с (0,0) экрана; reference — `ContentStart`/`HeroTextTop` (макет: 112/64 dp) и ширина `HeroTextWidth`.
   Причина: в `Home.tsx` (дерево задачи 199c) размещение героя не задано — компилятор честно рендерит дерево.
2. **Типографика героя/рядов/карточек**: генерация использует `MaterialTheme.typography.*`
   (прототип без обёртки MaterialTheme → дефолтная Material3-типографика); reference — явные размеры
   из токенов (34sp Bold / 13sp / 15sp; заголовки рядов 16sp).
3. **Подпись карточки**: у генерации `Text` без выравнивания — в углу карточки (TopStart);
   reference — BottomCenter с отступами (макет).
4. **Виньетка рельса и затемнение меню**: `ScrimRail`/`ScrimMenu` в генерации определены, но не
   вызываются (их нет в дереве `Home.tsx`); reference рисует виньетку рельса.
5. **Кольцо рельса**: генерация показывает кольцо на выбранной секции (иконка home — всегда);
   reference — только при раскрытом меню.
6. **Кроссфейд героя**: генерация показывает backdrop сразу, без dwell 250 мс + кроссфейд 250 мс
   при смене фокуса; reference делает оба.
7. **Определение READY home**: reference ждёт декодирования всех постеров первой строки;
   tsx — фокус r0i0 + декодирование постера r0i0 + fade 150 мс + буфер 150 мс (порт не даёт хосту
   состояние картинок — приближение зафиксировано в `HomeEntry.kt`).
8. **Навигация DOWN**: reference — `rememberedColumns` по строкам (после 3×RIGHT → r1i0, r2i0);
   tsx — Compose-фокус-поиск (ближайшая геометрия: r1i2, r2i2).
9. **Поведение рельса**: генерация — `clickable` + кольцо по выбранной секции; reference —
   фокус-механика меню (`menuOpen`/`menuIndex`).

## Не проверено

- Физический ТВ, аппаратные пункты (HDR/DV/AFR, декодирование) — вне объёма спайка (§8.2: только эмулятор).
- Точный визуальный гейт ±4 dp против макета — это §8.3 (измерения), не выполнялся.
- Переход OK → детали в tsx-флейворе на эмуляторе (скриншот-спецификация 8.2 — только дом и навигация).
- Живые сервисы (TMDB и пр.) — фикстура, без API-ключей.

## Инструменты

Gradle 9.9.1 (wrapper прототипа), AGP 9.5.1, Kotlin 2.4.21, Compose BOM 2026.09.00,
tv-material 1.1.0, Media3 1.11.1, Coil 3.6.3, OkHttp 5.5.1; Node 24.15.0, pnpm 12.5.1,
Python 3.14.10, Pillow 13.0.0; эмулятор `tv36x64` (Android 36 TV x86_64).

## Что исправлено по ходу (первая сборка падала)

1. `variant.sources.kotlin` в AGP 9.5.1 — nullable → `?.addGeneratedSourceDirectory`.
2. Node-плагин с дефолтным `distBaseUrl` ломал разрешение зависимостей (PREFER_PROJECT) →
   `distBaseUrl=null` + ivy-репозиторий в settings (образец корневого проекта).
3. `BuildConfig` не генерировался (AGP 9) → `buildFeatures.buildConfig = true`.
4. `TsxFocusRegistry` в `src/tsx` не видел `MainActivity` (общий источник) → перенесён в `src/main`.
5. Пропущен `import Composable` в `src/tsx/HomeEntry.kt`.