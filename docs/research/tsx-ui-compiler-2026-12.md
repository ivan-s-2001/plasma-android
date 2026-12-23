# Компилятор TSX-интерфейса Plasma TV

> **Архив.** Исследование и проект эксперимента от 2026-12-19, задача 198. Действующие правила приложения — [решения владельца](../11-decisions.md#решения). Отменённые выводы перечислены в [реестре](../11-decisions.md#отменено).

> **Продолжение (2026-12-20).** Инструмент получил название **Kiln** и будет разрабатываться в отдельном репозитории `plasma-media/kiln` (решение владельца 2026-12-20). Доказательство концепции остаётся в `tools/tsx-ui-compiler`.
> Состояние (решение владельца 2026-12-20): свой API `state`/`derived`/`effect` из §3 не вводить. Kiln использует сигналы в стиле Solid (`createSignal`, `createMemo`, `createEffect`, `onCleanup`, `batch`, `untrack`, `<Show>`, `<For>`, `<Switch>`/`<Match>`), как и nsh. Веб-вывод — Solid без перевода; Compose получает `mutableStateOf`, `derivedStateOf`, `LaunchedEffect`/`snapshotFlow`, `if` и `items(key)`.

По решению владельца от 2026-12-19 экран пишется один раз на ограниченном TSX. На этапе сборки Plasma генерирует Kotlin с прямыми вызовами Compose для Android и Solid с DOM для Tizen/webOS. Android-экран исполняется без JS-движка. Бизнес-логика, сеть и хранилище остаются на стороне ядра, сейчас Kotlin, в перспективе возможно Rust. Это эксперимент с принятой стоимостью собственного компилятора. Все предлагаемые API, фрагменты генерации и команды спайка ниже — **не проверено** запуском.

На Google TV, 4K HDR (Android 14, armeabi-v7a) idle PSS составил примерно 85 / 142 / 135–144 МиБ для Compose / Web / Flutter. Cold READY p95 — 1,53 / 2,86 / 2,08–2,18 с соответственно. Это результаты существующих прототипов с реальными постерами, по 10 холодных и тёплых запусков. В таблице Compose также имеет focus p95 226 мс и scroll p95 33,4 мс. Поэтому сравнение с Compose и проверка абсолютных бюджетов — два разных критерия. [Замер](../../legacy/experiments/ui-proto/results/TV-RUN.md), [контракт прототипов](../../legacy/experiments/ui-proto/CONTRACT.md), [исследование затрат](ui-runtime-overhead-2026-12.md), [исследование платформ](multiplatform-2026-12.md).

## 1. Предшественники

- **Mitosis.** `parseJsx` преобразует JSX в модель компонента, `MitosisNode` хранит дочерние узлы, свойства и привязки, `componentToSolid` выпускает Solid. Берём идею отдельной модели и двух независимых генераторов, плюс тестовые снимки вывода. Парсер Mitosis и его строковые фрагменты `bindings.*.code` пропускаем: Android-генератору нужны разрешённые символы, типы и собственные узлы выражений, чтобы выдать ошибку на исходной строке. [Парсер JSX](https://github.com/BuilderIO/mitosis/blob/e320f861f34426268c3812d343e4692ed1397ab4/packages/core/src/parsers/jsx/jsx.ts), [узел IR](https://github.com/BuilderIO/mitosis/blob/e320f861f34426268c3812d343e4692ed1397ab4/packages/core/src/types/mitosis-node.ts), [генератор Solid](https://github.com/BuilderIO/mitosis/blob/e320f861f34426268c3812d343e4692ed1397ab4/packages/core/src/generators/solid/index.ts).
- **Redwood.** `Row` и `Column` описаны в схеме с типизированными свойствами и слотами детей, а реализации работают через Compose и HTML flex. Берём идею закрытого каталога виджетов с типизированными слотами и проверкой наличия двух отображений каждого свойства. Например, `<Row gap={tokens.space.x3}>` становится Compose `Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3))` и DOM flex с `gap: var(--space-x3)`. Redwood widget tree, протокол обновления виджетов и его Gradle-плагин вне проекта, генератор выпускает прямые вызовы. [Схема виджетов](https://github.com/cashapp/redwood/blob/5c49a0bcc224b7fef10316bfdeb227639bcc42ec/redwood-layout-schema/src/main/kotlin/app/cash/redwood/layout/widgets.kt), [Compose](https://github.com/cashapp/redwood/blob/5c49a0bcc224b7fef10316bfdeb227639bcc42ec/redwood-layout-composeui/src/commonMain/kotlin/app/cash/redwood/layout/composeui/ComposeUiFlexContainer.kt), [DOM](https://github.com/cashapp/redwood/blob/5c49a0bcc224b7fef10316bfdeb227639bcc42ec/redwood-layout-dom/src/commonMain/kotlin/app/cash/redwood/layout/dom/HTMLFlexContainer.kt).

Исходники рассмотрены как референсы. Перед любым заимствованием проверить LICENSE выбранного коммита по правилам проекта.

## 2. Инвентарь Plasma

- **Главная.** `HomeScreen` использует внешний `LazyColumn`, `FocusManagedViewport`, `MediaRow`, `PosterCard`, отдельный hero и хвосты загрузки/повтора. Смена состава ряда проходит через `FocusHeld`/`HomeRowHold`. Оболочка отвечает за rail. [Код](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt), [макет](../design/design/screens/home.html), [хвост загрузки](../design/design/screens/home-row-loading-more.html), [повтор](../design/design/screens/home-row-more-error.html).
- **Детали.** Backdrop, метаданные, кнопки действий, фокусируемое описание, полное описание в слое, сезоны, связанные карточки. Различать переход в другую карточку и возврат из выбора файла/плеера. [Код](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/DetailsScreen.kt), [фильм](../design/design/screens/details-movie.html), [сериал](../design/design/screens/details-series.html), [описание](../design/design/screens/details-desc-sheet.html).
- **Поиск.** Микрофон, редактор, переход к вводу с телефона, история, сетка `LazyVerticalGrid` с `rememberGridFocus`. Текстовый ввод и IME владеют стрелками в режиме редактирования. Результаты показывают отдельные состояния загрузки, пустоты и ошибки. [Код](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/SearchScreen.kt), [ввод](../design/design/screens/search-typing.html), [результаты](../design/design/screens/search-results.html), [пусто](../design/design/screens/state-search-empty.html).
- **Настройки.** Меню слева, прокручиваемый раздел справа, выбор параметров, вложенная страница и возврат на вызвавшую строку. `SettingField` отдельно управляет вводом, применением и фокусом. [Код](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SettingsScreen.kt), [макет](../design/design/screens/settings.html), [подстраница](../design/design/screens/settings-torrserver.html).
- **Плеер.** `PlaybackScreen` оставляет видео в хосте и рисует градиенты, кнопки, seek, панели дорожек, подготовку и ошибки. Назад закрывает верхний слой и затем следует правилам выхода. [Код](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/playback/PlaybackScreen.kt), [оверлей](../design/design/screens/player.html), [дорожки](../design/design/screens/player-tracks.html), [буферизация](../design/design/screens/player-buffering.html).

В таблице первое поле — пример входного TSX, остальные — форма вывода или вызов адаптера. Имена без ссылки на текущую реализацию в репозитории обозначают планируемый контракт. `id` идентифицирует область, `focusId` — цель внутри области. `a.retry` и подобные ссылки обозначают разрешённые действия ядра. Состав компонентов сверяется с [реестром](../agents/shared-components.md), [дизайн-системой](../design/18-design-system.md), [TV UX](../05-tv-ux.md), [навигацией](../25-navigation.md) и [производительностью](../27-ui-performance.md).

| TSX и свойства | Kotlin/Compose | DOM/Solid | Правило фокуса |
| --- | --- | --- | --- |
| `<Screen id="home" initial="rail-home">…</Screen>` | `ContentZone(shell) { … }` в существующем хосте | `<main data-zone="home">…</main>` | Хост владеет маршрутами, входом и Back. Сохранённая цель при возврате имеет приоритет. |
| `<Column gap={tokens.space.x3}>…</Column>`, `<Row gap={tokens.space.x3}>…</Row>` | `Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3))` / `Row(horizontalArrangement = …)` | `<div class="column gap-x3">` / `<div class="row gap-x3">` | Контейнеры без собственной цели. Явные границы задаёт зона или список. |
| `<NavRail selected={data.section} onSelect={a.navigate}/>` | `NavRail(shell, current, onHome = …, onCatalog = …)` | `<nav>` с кнопками и `aria-current` | Left с границы контента открывает rail, Right/Back возвращает, OK выбирает. |
| `<LazyColumn id="feed" items={data.rows} keyBy="id">{row => …}</LazyColumn>`, `<LazyRow id={row.id} items={row.cards} keyBy="id">{card => …}</LazyRow>` | `LazyColumn` с `FocusManagedViewport`, `MediaRow` для ряда приложения, `LazyRow` для спайка | `<WindowedList axis="y">` / `axis="x"`, позиционированное окно | Последняя цель в каждом ряду, прокрутка до монтажа. Хвост скелетов без фокуса, явный retry с фокусом. |
| `<LazyGrid id="results" columns={6} items={data.cards} keyBy="id">{card => …}</LazyGrid>` | `LazyVerticalGrid` и `rememberGridFocus`, число колонок берётся из профиля раскладки | `<WindowedGrid columns={6}>` | При вертикальном переходе сохранить колонку, при короткой строке ограничить индекс. |
| `<Card item={card} focusId={card.id} onPress={() => a.open(card.id)}/>` | `PosterCard` через адаптер представления приложения или `MediaArtworkCard` для общего artwork | `<button class="poster">` с картинкой, подписью и прогрессом | Одна цель на карточку, длинное OK передаётся общему меню приложения. |
| `<Image asset={card.poster} alt="" size={tokens.image.poster} placeholder="skeleton" fade={tokens.motion.fast}/>` | Artwork внутри `MediaArtworkCard`, для отдельного изображения `AsyncImage` и `Skeleton` | `<Artwork>` выводит фиксированный контейнер, скелет и `<img decoding="async">` | Изображение и скелет без собственного фокуса. Пустой alt при дублирующей подписи. |
| `<Text value={card.title} style={tokens.type.titleM} maxLines={2}/>` | TV `Text` с типографикой и `TextOverflow.Ellipsis` | `<span class="title-m clamp-2">` | Без фокуса. Описание с действием — отдельный `Focusable` и адаптер `DescriptionBlock`. |
| `<Backdrop asset={data.hero} preset="home"/>`, `<Scrim preset="playerBottom"/>` | app `Backdrop`/`BackdropFrame` и `playerBottomShade()`, готовые градиенты в адаптере пресета | `<div class="backdrop home">` и декоративный `<div class="player-bottom">` | Декоративный слой, `aria-hidden`, `pointer-events: none`. |
| `<Focusable focusId="description" onPress={a.showDescription}>…</Focusable>` | `FocusRequester` и `plasmaFocus` на одном TV `Surface`; `DescriptionBlock` где применим | `<button tabindex={…}>` | Оборачивает пассивный контент; вложенную активную цель отклоняет валидатор. |
| `<Button focusId="watch" label={data.watchLabel} enabled={data.canPlay} onPress={a.watch}/>` | `app.plasmatv.design.Button` / `OutlinedButton` | `<button disabled={…}>` | Disabled исключается из обхода; действие получает одно OK. |
| `<Dialog id="resume" title={data.resumeTitle} initial="continue" onDismiss={a.close}>…</Dialog>` | `OptionSheet` либо `ModalLayer`/`PlayerSheet` | модальный `role="dialog" aria-modal="true"`, остальной экран выведен из обхода | Только цели верхнего слоя, Back закрывает, затем восстанавливается вызвавшая цель. |
| `<Tabs id="season" items={data.seasons} selected={data.seasonId} onSelect={a.season}/>` | `SegmentedTabs` или `GenreTab`, преобразование ID ↔ индекс в адаптере | `role="tablist"`, кнопки `role="tab"` и `aria-selected` | Стрелки двигают фокус, OK меняет выбор. |
| `<SearchField focusId="query" value={data.query} onInput={a.edit} onSubmit={a.search}/>` | `SearchField`, хост IME и голосового ввода | `<input type="search">` и хост экранной клавиатуры | Режим ввода локально отдаёт клавиши редактору, Back сначала закрывает редактор. |
| `<SettingRow focusId="engine" label={data.label} value={data.value} onPress={a.openEngine}/>` | `SettingsPage`, `SettingRow` и `SwitchRow` | меню `<nav>` и кнопка строки в `<section>`, `role="switch"` для переключателя | Правый вход в раздел восстанавливает его элемент, Back возвращает вызывающую строку. |
| `<PlayerOverlay model={data.controls} onSeek={a.seek} onToggle={a.toggle}/>` | `GlassIconButton`/`PlayerIconButton`, `PlayerProgress`, `PlayerPanel`; `SurfaceView` и Media3 в хосте | `<section>` с кнопками, `role="slider"` и отдельной панелью дорожек, над видео хоста | Стрелки на seek управляют позицией. Скрытый оверлей исключён из обхода. |
| `<ContentState phase={data.phase} onRetry={a.retry}/>` | `LoadingView`/`ErrorView`/`EmptyView`, общий `ContentState` | `<section aria-busy={…}>`, `role="status"` или видимая кнопка повтора | Только явное действие получает фокус, ожидание никогда его не перехватывает. |

## 3. Диалект TS

Один файл содержит один экспортируемый компонент-функцию с параметром-интерфейсом. Пропсы и DTO глубоко readonly, функции компонентов образуют ациклический граф. Допустимы `const`, доступ к полю по имени, литералы и чистые типизированные выражения `===`/`!==`, `!`, `&&`/`||` на boolean, `??` и тернарный оператор. `if` используется для раннего возврата либо дерева ветвей с возвратом в каждой ветви. Пустая ветвь — `null`. Импортируются компоненты диалекта, сгенерированные типы, символы Plasma API и токенов; разрешение по символу TS, с учётом alias. Узлы JSX всегда вызывают известный компонент. Строки интерфейса приходят локализованными от адаптера или как ключи ресурсов, текст фикстуры приходит из данных.

`readonlyItems.map(item => <Tab key={item.id} …/>)` допускается только в JSX для малых наборов в пределах явно ограниченного контрактом слота. TSX `key` обязателен и берётся из стабильного поля элемента. Kotlin использует `for (item in items) key(item.id) { … }`, Solid выпускает `<For>` с канонизацией элемента по ID. Для длинных списков `items` + `keyBy` и слот одного элемента становятся узлом виртуального списка. Индексы допустимы для расчёта позиции, ключи хранят идентичность.

`state(initial)` владеет локальным значением на экземпляр компонента и ключ, `derived(() => expr)` вычисляет чистое значение, `effect([deps], () => focus.request(id))` выполняет разрешённый UI-эффект после монтажа. Объявления только на верхнем уровне тела до возвратов. Для `state` запись разрешена через `.set` внутри effect из закрытого списка операций, например сброс локального индикатора при смене `routeEpoch`. Событийные обработчики содержат один вызов типизированного действия, включая события изменения текста или фокуса. Для диалогов, выбора вкладки и других действий вызванных пользователем состояние изменяет контроллер. `effect` имеет явный список зависимостей, запрещено читать скрытые сигналы и писать зависимость прямо или через `derived`. Новый запуск отменяет предыдущее ожидание. Уход из композиции очищает запрос, таймер или подписку, созданные адаптером.

| TS/схема | Kotlin | Граница |
| --- | --- | --- |
| `string`, `boolean` | `String`, `Boolean` | Сравнение строк по значению. |
| `Int32`, `Float64` | `Int`, `Double` | В TS/JS объявленные схемой branded number. DTO валидирует диапазон 32-битных целых и конечность чисел. Арифметика v0 вне диалекта. |
| `Millis` | `Long` | JS safe integer в миллисекундах, диапазон проверяется адаптером. Opaque ID всегда строка. |
| `T \| null` | `T?` | Поле обязательно, значение явно nullable. Для ветви доступен narrowing; `undefined` и необязательные поля исключены. |
| `"home" \| "search"` как schema enum | `enum class Section` с явным wire-значением | DOM получает строковый discriminant, неизвестное значение фиксируется адаптером как несовместимость. |
| `ReadonlyArray<T>`, readonly interface | `ImmutableList<T>`, `@Immutable data class` при доказанной глубокой неизменяемости | Обычный массив копируется/нормализуется один раз на входе. |
| Закрытый tagged variant из схемы | `sealed interface` и именованные варианты | `if (x.kind === "ready")` → `if (x is Ready)` / обычный guard TSX. |
| `LengthToken`, `ColorToken`, `DurationToken` | `Dp`, `Color`, `Int` | Раздельные типы, lookup по статическому пути. CSS использует переменные и миллисекунды. |

Диагностика `repo/path.tsx:строка:столбец PXnnn сообщение`, строки и столбцы с единицы. Приведены точные сообщения v0; расширения языка требуют теста на обе цели и нового правила в таблице.

| Запрещённый пример | Диагностика |
| --- | --- |
| `import React from "react"`, `import("./x")`, `require("x")` | `PX001 Разрешён только статический импорт из Plasma UI API, схемы и компонентов диалекта.` |
| `fetch(url)`, `XMLHttpRequest`, `localStorage`, `document`, `window`, `setTimeout` | `PX002 Глобальный или платформенный API недоступен. Передайте данные через порт ядра.` |
| `any`, `unknown`, `x as Card`, `x!`, `@ts-ignore` | `PX003 Обход проверки типов в TSX запрещён.` |
| `foo?: T`, `undefined`, `number` без уточнения, произвольный union или generic автора | `PX004 Тип не входит в диалект Plasma. Используйте тип схемы или обязательное nullable-поле.` |
| `class`, `new`, `let`, `for`, `while`, `try`, арифметика, рекурсия, произвольный вызов в выражении | `PX005 Конструкция вне диалекта. Используйте компонент, чистое выражение или декларативный список.` |
| `<div>`, `<C/>` с динамическим C, `{...props}`, `style={{…}}`, HTML-инъекция | `PX006 JSX принимает явные свойства зарегистрированного компонента Plasma.` |
| `gap={12}`, `color="#fff"`, динамический `tokens.colors[name]` | `PX007 Для свойства нужен статический токен указанного типа.` |
| `onPress={async () => …}`, `onPress={() => { a.open(id); a.log(); }}`, прямое присваивание в обработчике | `PX008 Обработчик должен вызывать одно действие порта с типизированными аргументами.` |
| `items.map((x, i) => <Card key={i}/>)`, `keyBy="index"`, `.map` в неограниченном слоте | `PX009 Укажите стабильный ключ элемента. Для длинного списка используйте LazyRow, LazyColumn или LazyGrid.` |
| `if (x) state(…)`, `effect([], () => fetch(…))`, запись зависимости внутри effect | `PX010 State, derived и effect объявляются в начале компонента. Эффект принимает явные зависимости и разрешённую UI-операцию без циклов.` |
| `<Focusable><Button …/></Focusable>`, повтор статического `focusId` в зоне | `PX011 Зона требует уникальные цели без вложенных интерактивных элементов.` |

TS-диагностики сохраняют исходный код `TS…`. Для запрещённой конструкции приоритет у самого внешнего нарушения, например async в обработчике даёт PX008, даже если в нём есть await. Дубли ключей пришедших данных обнаруживаются при адаптации снимка и возвращают ошибку контракта без частичного обновления окна.

## 4. Порт ядра

Один файл `home.ui.json` хранит версию, записи, варианты, тип снимка и методы действий с аргументами, привязанными к ID. Например, фрагмент (формат v0, `T[]` означает readonly list):

```json
{
  "version": 1,
  "records": {
    "CardUi": { "id": "String", "title": "String", "poster": "ArtworkRef?" },
    "RowUi": { "id": "String", "title": "String", "cards": "CardUi[]" }
  },
  "variants": {
    "HomeUi": {
      "loading": {},
      "ready": { "rows": "RowUi[]" },
      "empty": { "message": "String" },
      "error": { "message": "String", "canRetry": "Boolean" }
    }
  },
  "port": {
    "snapshot": "HomeUi",
    "actions": { "open": { "id": "String" }, "retry": {} }
  }
}
```

`ArtworkRef` — встроенный тип разрешённого ресурса с ключом кеша; адрес разрешает хост. До проверки TSX генератор выпускает декларации вместе с TS-типами Plasma API. Kotlin и TS/JS получают одинаковые варианты и порядок аргументов. JavaScript-вывод использует обычные объекты для снимка и порт хоста, для внешнего входа — сгенерированный валидатор обязательных полей, типов и версии. Для in-process Kotlin порт реализует слой экрана поверх ViewModel. Прослойка TS/JS для Tizen/webOS поставляет текущее значение и синхронную подписку с отпиской; реализация связи с ядром зависит от платформы (см. Q2).

```kotlin
interface HomePort {
    val snapshots: StateFlow<HomeUi>
    fun open(id: String)
    fun retry()
}
```

```ts
export interface HomePort {
  current(): HomeUi;
  subscribe(listener: (snapshot: HomeUi) => void): () => void;
  open(id: string): void;
  retry(): void;
}
```

Хост Compose читает `collectAsStateWithLifecycle()`; Solid создаёт сигнал из `current()`, подписка сразу воспроизводит последний снимок и снимается через `onCleanup`. В компонент передаются только снимок и действия. `retry()` возвращается сразу: хост запускает отменяемую операцию, сериализует повтор на уровне контроллера и публикует результат в снимке. Для первой загрузки `loading`, для фонового запроса сохранить `ready` и добавить фазу конкретного ряда (следующее расширение схемы), для успешной пустоты `empty`, для сбоя `error`. Ядро сбрасывает поколение запроса при смене профиля/языка и игнорирует старые ответы, включая завершение старой операции после старта новой. Статус свежести приходит из единого источника приложения. Порт никогда не передаёт клиент HTTP, хранилище, сырой exception или учётные данные. Хост изображений получает лишь ссылку на разрешённый ресурс; загрузка каталога и авторизация находятся в адаптере ядра.


## 5. Компилятор и включение в сборку

1. **Frontend.** `tools/tsx-ui-compiler/` — отдельный pnpm-пакет. Предложенный pin для парсера — `typescript@5.9.3` с JS Compiler API, независимо от `typescript@7.0.2` в веб-прототипе. `createProgram` с `jsx: Preserve`, `strict` и `noEmit`, фиксированным списком корней и разрешённых импортов читает AST. `getTypeChecker()` проверяет тип, narrowing, API по символу и ацикличность. Компилятор читает исходники как данные и никогда их не выполняет. [Compiler API](https://github.com/microsoft/TypeScript/wiki/Using-the-Compiler-API), [пакет веб-прототипа](../../legacy/experiments/ui-proto/web/package.json).
2. **IR.** У каждого узла `span = { file, start, end }`, путь относительно корня, смещения UTF-16 в исходном файле. `Module(components, schemaVersion)`, `Component(name, props, locals, body)`, `Local(Const | State | Derived | Effect)`. Узлы UI — `Element(primitiveId, props, namedSlots)`, `ComponentCall(symbol, props)`, `Fragment(children)`, `If(test, then, else)`, `Each(items, keyField, itemBinding, body)`, `LazyList(axis, id, items, keyField, window, body)`, `Empty`. Grid — `LazyList` с числом колонок. Выражения — `Literal`, `Ref`, `Field`, `Compare`, `BoolOp`, `Coalesce`, `Select`, `ReadState`, `TokenRef`, `ActionRef`, `ActionCall`. Effect содержит `deps` и одну типизированную UI-операцию. Ни один узел не хранит выполняемый текст. Например, `<LazyRow id={row.id} items={row.cards} keyBy="id">…</LazyRow>` — `LazyList(x, Field(row,id), Field(row,cards), id, …)`. Обе цели получают одинаковый ключ и ссылку на позицию `keyBy`.
3. **Два генератора.** Статические таблицы переводят primitive ID и токены в Compose symbols и Solid components. `android/`: `@Composable`, вызовы `items`/адаптеров, значения без промежуточных деревьев; `dom/`: Solid JSX и CSS-переменные, `If` становится реактивным `Show` с веткой fallback, `Each` — `For`. Декларация с пропущенным целевым отображением ошибочна ещё до записи файлов. В Android библиотека `:ui:design` остаётся источником компонентов; экранные интеграции и generated source set принадлежат `:app-tv`. Будущий `ui/tsx/` содержит экраны, schema и каталог токенов; `tv-web/` — веб-хост и его адаптеры, отдельный от `remote-web`. Спайк использует существующие standalone-сборки.
4. **Форматирование и карты.** Генераторы сохраняют происхождение строк до форматирования. Для окончательных `.kt` применить закреплённый ktlint CLI, для `.tsx`/CSS — Prettier из lockfile. Для карты Kotlin вставить служебные комментарии с ID перед отображаемыми инструкциями/свойствами, затем после форматирования прочитать маркеры и сопоставить логические диапазоны финальных строк. Оставить комментарии для стабильных координат и объяснимости, рядом `.kt.map.json` со строками/столбцами диапазона и исходным span. Gradle-диагностика показывает исходный TSX рядом с оригинальной ошибкой Kotlin. Для DOM использовать те же маркеры в комментариях или границах JSX-выражений, выпустить `.tsx.map` v3 по окончательному тексту. Сборочный Vite plugin подхватывает эту карту до Solid-преобразования и компонует с его картой. Перевод `Card.kt:38:9` и позиции DOM-вывода на строку TSX с `onPress` — отдельный тест после форматирования. На первом шаге карты точны до JSX-свойства или инструкции, синтетические импорты имеют только привязку к файлу.
5. **Gradle.** Зарегистрировать `generatePlasmaUi<Variant>` с `@OutputDirectory` и подключить в `androidComponents.onVariants` через `variant.sources.kotlin?.addGeneratedSourceDirectory(...)` под `build/generated/plasma-ui/<variant>/kotlin`. Проверить точный API AGP на спайке. Карты идут в отдельный каталог сборки, DOM не входит в Android assets. Повторно использовать уже закреплённый `com.github.node-gradle.node` с `download=true`, Node 24.15.0 и pnpm 12.5.1. Пакеты компилятора ставить отдельной `PnpmTask` с `--frozen-lockfile` и его рабочим каталогом. Подключение к Android только как task dependency через generated sources. Web вызывает тот же CLI перед Vite. [Действующий образец Node и generated assets](../../legacy/app-tv/build.gradle.kts).
6. **Детерминизм и инкрементальность.** Входы — compiler sources/lockfile, TSX со всеми транзитивными импортами, схема, Kotlin-токены и DOM mapping, конфиг и версии форматтеров, целевой профиль. Пути относительные, порядок стабилен, без timestamps. Сначала Gradle up-to-date для всего набора, затем кеш по модулю с отпечатками входов и транзитивных сигнатур. Форматировать и заменять только изменённые файлы. Генерировать во временный каталог, проверять и публиковать выходы вместе с manifest, удалять устаревшие имена только из manifest. Ошибка останавливает сборку. Разные задачи/варианты имеют разные output directories. Тест изменения одного экрана проверяет, что чужие байты не меняются, удалённый TSX убирает Kotlin и его карту.

## 6. Генерация и трудные места

Фрагмент одного компонента внутри готового снимка главной. `actions` — из порта, `restore` — read-only данные хоста с запросом восстановления для маршрута. `Motion` и `Image` в этом примере используют профиль спайка.

```tsx
interface RailProps {
  readonly row: RowUi;
  readonly actions: HomePort;
  readonly restore: RestoreRequest | null;
}

export function HomeRail(p: RailProps) {
  const empty = derived(() => p.row.cards.length === 0);
  const motionReady = state(false);
  effect([p.restore], () => focus.restore(p.restore));
  effect([], () => motionReady.set(true));

  if (empty.value) return null;
  return (
    <Column gap={tokens.space.x3}>
      <Text value={p.row.title} style={tokens.type.titleM} maxLines={1}/>
      <LazyRow id={p.row.id} items={p.row.cards} keyBy="id">
        {card => (
          <Focusable focusId={card.id} motion={tokens.motion.protoPoster}
                     onPress={() => p.actions.open(card.id)}>
            <Image asset={card.poster} alt="" size={tokens.image.poster}
                   placeholder="skeleton"
                   fade={motionReady.value ? tokens.motion.fast : tokens.motion.none}/>
            <Text value={card.title} style={tokens.type.titleM} maxLines={2}/>
          </Focusable>
        )}
      </LazyRow>
    </Column>
  );
}
```

`motionReady` включает переход для появления изображения после первого монтажа. Параметр fade фиксируется в момент декодирования конкретного ресурса. Длина коллекции — разрешённое типизированное свойство, `.length` становится `.size`. Выбор между двумя статическими ссылками на токены сохраняет их тип в обеих ветвях.

```kotlin
@Immutable
data class CardUi(val id: String, val title: String, val poster: ArtworkRef?)

@Immutable
data class RowUi(val id: String, val title: String, val cards: ImmutableList<CardUi>)

@Composable
fun HomeRail(row: RowUi, actions: HomePort, restore: RestoreRequest?, focus: RouteFocus) {
    val motionReady = remember { mutableStateOf(false) }
    // derived без snapshot-зависимостей вычисляется как чистое выражение.
    val empty = row.cards.isEmpty()
    LaunchedEffect(restore) { focus.restore(restore) }
    LaunchedEffect(Unit) { motionReady.value = true }

    if (empty) return
    Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        val list = rememberRailState(focus, row.id)
        LazyRow(state = list) {
            items(row.cards, key = { it.id }, contentType = { "poster" }) { card ->
                val target = remember(row.id, card.id) { FocusRequester() }
                val currentActions = rememberUpdatedState(actions)
                val onPress = remember(card.id) { { currentActions.value.open(card.id) } }
                val modifier = Modifier
                    .onFocusChanged { if (it.isFocused) focus.landed(row.id, card.id) }
                    .focusRequester(target)
                RegisterTarget(focus, row.id, card.id, target)
                ProtoFocusable(modifier, ProtoMotion.Poster, onPress) {
                    ProtoArtwork(
                        asset = card.poster,
                        width = ProtoSize.PosterWidth,
                        height = ProtoSize.PosterHeight,
                        fadeMs = if (motionReady.value) ProtoMotion.ImageFadeMs else 0,
                    )
                    Text(card.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                }
            }
        }
    }
}
```

`ProtoFocusable` устанавливает единственный focus target после переданного modifier. На `Card` приложения такой modifier передаётся существующей интерактивной карточке. Ключи `remember` содержат все изменяемые ID захвата. `rememberUpdatedState` доставляет актуальный порт даже при смене адаптера, сохраняя ссылку на callback. При необходимости стабильный контейнер `@Stable` хранит изменяемые поля только в Compose snapshot state, с гарантией уведомления. Произвольный `List`, класс со скрытой mutable-коллекцией и интерфейс порта аннотацией не стабилизируются. `derivedStateOf` нужен только при snapshot-зависимости, когда вход меняется чаще результата. Порт с часто меняющейся позицией воспроизведения разделяется на медленный снимок и чтение позиции в узле прогресса.

```tsx
export function HomeRail(p: RailProps) {
  const empty = createMemo(() => p.row.cards.length === 0);
  const [motionReady, setMotionReady] = createSignal(false);
  createEffect(() => p.restore, request => restoreRouteFocus(request));
  onMount(() => setMotionReady(true));

  return (
    <Show when={!empty()}>
      <div class="column gap-x3">
        <span class="title-m clamp-1">{p.row.title}</span>
        <WindowedList axis="x" id={p.row.id} items={p.row.cards} keyBy="id">
          {(card) => (
            <FocusButton zone={p.row.id} id={card().id} class="proto-poster"
                         onClick={() => p.actions.open(card().id)}>
              <Artwork asset={card().poster} alt="" size="poster"
                       placeholder="skeleton" fade={motionReady() ? "fast" : "none"}/>
              <span class="title-m clamp-2">{card().title}</span>
            </FocusButton>
          )}
        </WindowedList>
      </div>
    </Show>
  );
}
```

`WindowedList` и `FocusButton` — предлагаемые адаптеры, `card()` — accessor на каноническую запись, которая сохраняется, пока ID смонтирован. Solid 2 получает зависимости через getter `createEffect`, отмену restore выполняет host при новом request, закрытии зоны или размонтировании эффекта. `Show` держит реактивные чтения внутри ветви. Замыкание читает текущий `p.actions` при OK. Классы генерируются из каталога токенов.

### Фокус, прокрутка и списки

- Снимок **в хосте маршрута** хранит `(profile, routeEntry, zone, rowKey, itemKey, offset)` и последнюю цель каждого ряда. При возврате разрешить ID в текущих данных, прокрутить вертикальную ось к ряду и горизонтальную к элементу, дождаться измеренной цели, затем подтвердить фактический фокус. При временной загрузке запрос остаётся pending, пока эпоха маршрута актуальна. Новая команда пользователя или открытие модалки отменяет restore. Исчезнувший ID: ближайший оставшийся элемент по прежнему порядку, затем первая доступная цель зоны, затем rail. Не ждать фреймы в цикле без предела: после измерения окна и одного повторного кадра выбрать доступный fallback или ожидать изменения снимка. Compose использует `LazyListState.scrollToItem`, регистрацию `FocusRequester` через `DisposableEffect` и защищённый `requestFocus()`; DOM — `scrollTo`, привязку ref и `element.focus({ preventScroll: true })` с проверкой `activeElement`.
- Таблица переходов по областям обрабатывает направления до нативного поиска на явных границах: Left с первого постера → rail, Right/Back из rail → сохранённая карточка, Up/Down → запомненный элемент соседнего непустого ряда, Left/Right в ряду → соседний доступный ID. При модалке доступны только её цели, при seek/IME клавиши отдаёт себе соответствующий контрол. OK доставляется одной кнопке, повтор OK не вызывает второе действие; удержанная стрелка двигает согласно очереди событий, новый pending target заменяет старый. Compose использует `focusProperties`/`focusRow`/`FocusShell` там, где совпадает правило, и `onPreviewKeyEvent` для границ, требующих материализации. DOM обрабатывает `keydown` на корне активной области, отменяет браузерное действие только для обработанного события и использует roving tabindex с реальным DOM-фокусом. Коды Back пультов нормализует платформенный хост. Проверять последовательность фактически сфокусированных ID через callback/`activeElement`, включая сценарии из [правил исполнителя](../agents/prompts/executor.md#7-пограничные-кейсы-из-практики).
- Общий ключ задаёт идентичность для Compose `items(key, contentType)` и DOM окна. В спайке размеры фиксированы, DOM вычисляет диапазон по шагу и viewport с overscan, хранит пустое пространство прокрутки, переиспользует смонтированные ID при сдвиге окна и освобождает вышедшие узлы после смены фокуса. Compose начинает с одного экрана заранее через `LazyLayoutCacheWindow` и проверяет фактическое количество смонтированных карточек отдельно от prefetch. Растущая после dwell карточка реальной главной потребует измеренных offsets (см. Q3). При вставке и перестановке фокус остаётся по ID, snapshot под курсором удерживается существующей политикой `HomeRowHold`. [Фокус в Compose](../../legacy/ui/design/src/main/kotlin/app/plasmatv/design/Focus.kt), [ряды](../../legacy/ui/design/src/main/kotlin/app/plasmatv/design/MediaRow.kt), [индексы веб-референса](../../legacy/experiments/ui-proto/web/src/nav.ts).

### Артворк, движение и бюджет Android

Для `motion={tokens.motion.protoPoster}` профиль спайка преобразует фокус в scale 1,1 за 150 мс. Kotlin переиспользует `animateFloatAsState` и читает значение в `graphicsLayer { scaleX = …; scaleY = … }`. DOM использует `transform: scale(var(--proto-poster-scale))` и `transition: transform var(--motion-fast)` на реально фокусируемом элементе, без изменения размеров окна списка. Скелетон и картинка совпадают по геометрии, после декодирования меняется только alpha/opacity за 150 мс. Hero спайка меняется после dwell 250 мс с кроссфейдом 250 мс под постоянными scrim. Для реального приложения используются его `PlasmaMotion`, dwell и профиль `MediaArtworkCard`; на главной масштаб ряда в движении 1,0, раскрытие после dwell и готовности backdrop. Режим уменьшения движения для приложения отключает раскрытие и сохраняет видимую рамку. [Токены](../../legacy/ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt), [ДС 6 и 8.1](../design/18-design-system.md), [Compose-референс спайка](../../legacy/experiments/ui-proto/compose/src/main/kotlin/app/plasmatv/proto/compose/screens/HomeScreen.kt).

Kotlin вызывает текущий Coil 3 хоста с ключом ресурса и размером от layout, сохраняет память/диск и отмену загрузки при выходе из окна, ограничивает предзагрузку видимым диапазоном и согласованным запасом. DOM выбирает размер из доступных вариантов изображения, оставляет HTTP-кеш браузеру, использует `img.decode()` и при ошибке/позднем декодировании сверяет ключ текущего ресурса. Тот же guard в Compose оберегает переиспользуемый слот от старого результата. Оба хоста оставляют плейсхолдер при сбое, освобождают обработчики и снимают анимацию скелета после замены. Скримы статичны в координатах слоя: в приложении берётся существующее кеширование градиентов и `bakeBackdrop`, в спайке сохраняются исходные проходы композиции для сравнимости. [Backdrop приложения](../../legacy/app-tv/src/main/kotlin/app/plasmatv/tv/ui/components/Backdrop.kt), [веб-референс](../../legacy/experiments/ui-proto/web/src/screens/home.tsx).

В release Kotlin выполняет тот же набор операций, что ручной экран: прямой статически типизированный вызов composable, ленивые items, измерение и отрисовка штатным Compose, общий Coil. Нет интерпретации AST, рефлексии по свойствам, нового дерева виджетов, JSON round-trip Android и JS-движка для TV UI. Для сравнения проверяем стоимость оставшихся адаптеров: DTO нормализуется на границе обновления, неизменные строки переиспользуются, focus registry ограничен окном и памятью маршрута, а обработчики создаются при создании keyed slot. Генератор не оборачивает каждую карточку дополнительными layout nodes и не создаёт копии графических слоёв на каждую рекомпозицию. Тождество стоимости — **не проверено** до измерений.

## 7. Проверки будущей реализации

| Слой | Приёмка |
| --- | --- |
| Frontend и goldens | Вход с nullable, ветвями, слотом списка, событиями, токеном и эффектом. Снимки IR, отформатированных Kotlin и DOM, карты и диагностики включают позицию. Для каждой группы PX — отрицательная фикстура. На повторной генерации выходы побайтно равны. |
| Компиляция | Generated Kotlin входит в standalone Android release build под реальным Kotlin Compose plugin, DOM проходит `tsc --noEmit` и Vite production build. Намеренная порча ссылки на символ в генераторе должна ломать соответствующую сборку с указанием исходного TSX. |
| Сценарии | Реальные стрелки/OK/Back: до конца ряда, между рядами в обе стороны, пустой ряд, rail, детали и возврат на offscreen карточку, удалённая цель, ответ после смены профиля для реальной миграции. Проверить отсутствие перехвата фокуса скелетом, точный порядок ID и число действий. |
| Визуал | Скриншоты Compose и DOM на одной фикстуре, 1920×1080, одинаковый DPR/координаты, Inter, одинаковые выбранный ID и фаза загрузки. Сопоставить с `home.html` (fixture gate ±8 dp по контракту), проверять рамку, тень, full-bleed, scrim, наложение рядов, длиннейшее русское название, покадровые состояния fade. Для переноса реального приложения допуск ±4 dp и правила DС. |
| Измерения | `measure/measure.py`: одинаковые APK build type, ABI, fixture/out с реальными фото, задержка сервера, девайс, число запусков и сценарий. Сравнивать baseline и generated Compose по cold/warm READY, idle/scroll/player/cycle PSS, scroll frame и focus p95. Отдельно фиксировать абсолютные бюджеты контракта и деградацию относительно свежего ручного Compose. SurfaceFlinger presentation interval не подменяет время кадра FrameTimeline; отсутствующие p99/jank или оторванные маркеры — «не проверено». |

Предлагаемый порог спайка относительно ручного Compose: idle PSS ≤ +20 МиБ, cold READY p95 ≤ +250 мс; focus и scroll p95 не растут более чем на один интервал экрана (при 60 Гц 16,7 мс). Контракт дополнительно требует абсолютные focus p95 ≤ 100 мс и frame p95 ≤ 33,3 мс. Исторический baseline их пересёк, поэтому отдельно выводим известный исходный провал и факт регрессии. Скачок около границы повторить парой прогонов до вывода. [Контракт измерений](../../legacy/experiments/ui-proto/CONTRACT.md), [фактические возможности measure.py](../../legacy/experiments/ui-proto/measure/README.md), [TV-отчёт](../../legacy/experiments/ui-proto/results/TV-RUN.md).


## 8. Спайк для локального Qwen

Вход — этот документ, [контракт прототипов](../../legacy/experiments/ui-proto/CONTRACT.md), [ручной Compose](../../legacy/experiments/ui-proto/compose/src/main/kotlin/app/plasmatv/proto/compose/screens/HomeScreen.kt) и [ручной DOM](../../legacy/experiments/ui-proto/web/src/screens/home.tsx). Цель — одна реализация дерева главной (загрузка, ошибка, rail, hero, 8×40, карточки, OK) на `Home.tsx`. Детали и плеер берутся из существующих прототипов, в том числе для `measure.py`, поэтому генерация этих экранов в спайк не входит. Ручная главная остаётся контрольной сборкой. Выход Kotlin получает application ID `app.plasmatv.proto.tsx`, DOM работает в браузере и при желании в существующей измерительной WebView-оболочке. Корневой production build, сетевой протокол и фикстура остаются за пределами файлов спайка. Каждый шаг сначала выполняется на синтетической фикстуре, после визуального gate измерения требуют уже подготовленных реальных постеров.

### 8.1. Frontend, схема и goldens

Разрешённые файлы относительно корня, всё новое:

- `tools/tsx-ui-compiler/{package.json,pnpm-lock.yaml,tsconfig.json,.gitignore}`.
- `tools/tsx-ui-compiler/src/{cli.ts,schema.ts,frontend.ts,ir.ts,emit-kotlin.ts,emit-dom.ts,format-map.ts}`.
- `tools/tsx-ui-compiler/test/{compiler.test.ts,fixture.ui.json,Fixture.tsx,golden.json}`. В `golden.json` поля для двух текстов и двух карт.
- `experiments/ui-proto/tsx/{Home.tsx,home.ui.json,tokens.json}`.

1. Подготовить schema для `HomeUi`, `RowUi`, `CardUi`, включая метаданные hero из текущей фикстуры. `Home.tsx` владеет деревом, ветвями загрузки, ошибки и готового состояния, двумя списками и событиями. Набор примитивов зафиксировать в тестовой матрице `Screen, Column, Row, NavRail, Backdrop, Scrim, LazyColumn, LazyRow, Card/Focusable, Text, Image, ContentState, Button`. Для сокращённого v0 принять только конструкции, нужные `Fixture.tsx` и `Home.tsx`. Неизвестный AST выдаёт PX005 или более конкретную диагностику `3.
2. Объявить скрипты `test` и `generate` в package.json. `generate` принимает `--entry, --schema, --tokens, --target, --out`. На Kotlin выпускать `Home.generated.kt`, `HomePort.generated.kt` и карты, на DOM `Home.generated.tsx`, `HomePort.generated.ts`, `tokens.generated.css` и карты. Тест запускает генерацию дважды, сравнивает с golden и проверяет ошибки на запрещённой конструкции, нестабильном ключе и неверном токене. Поменять один текст в тестовой фикстуре: меняются нужный Kotlin/DOM и их карты, структура IR сохраняется.

```sh
pnpm --dir tools/tsx-ui-compiler install --frozen-lockfile
pnpm --dir tools/tsx-ui-compiler test
pnpm --dir tools/tsx-ui-compiler generate --entry ../../experiments/ui-proto/tsx/Home.tsx --schema ../../experiments/ui-proto/tsx/home.ui.json --tokens ../../experiments/ui-proto/tsx/tokens.json --target kotlin --out ../../experiments/ui-proto/compose/build/tsx-preview
pnpm --dir tools/tsx-ui-compiler generate --entry ../../experiments/ui-proto/tsx/Home.tsx --schema ../../experiments/ui-proto/tsx/home.ui.json --tokens ../../experiments/ui-proto/tsx/tokens.json --target dom --out ../../experiments/ui-proto/web/build/tsx-preview
```

Приёмка — обе цели с идентичными ключами и отрицательными тестами. Стоп — примитив требует произвольного JS или вставки сырого Kotlin: приложить минимальный TSX и диагностику, сузить следующий шаг только после решения координатора. Точный pin ktlint CLI и Prettier выбирается и фиксируется в первом патче (см. Q1).

### 8.2. Android-адаптер и две release-сборки

Изменить `experiments/ui-proto/compose/build.gradle.kts`, `experiments/ui-proto/compose/src/main/kotlin/app/plasmatv/proto/compose/{ProtoApp.kt,ProtoTokens.kt}`. Добавить по одному `HomeEntry.kt` в `src/reference/kotlin/app/plasmatv/proto/compose/` и `src/tsx/kotlin/app/plasmatv/proto/compose/`, плюс `src/tsx/kotlin/app/plasmatv/proto/compose/{TsxHomeBindings.kt,TsxFocus.kt}`, все пути `src/…` внутри standalone Compose-прототипа.

1. Создать flavors `reference` и `tsx`. `HomeEntry(state)` в reference воспроизводит исходную ветку Home и её loading/error, используя существующие функции из `ProtoApp.kt`; в tsx подключает сгенерированное дерево и host actions из `ProtoAppState`. Сохранить namespace `app.plasmatv.proto.compose` и имя activity; в tsx установить только другой application ID. В production-ready пути `ProtoApp` по-прежнему передаёт детали и плеер текущим функциям. Изменение файла ручной главной допустимо лишь если выявится необходимое извлечение механизма, тогда остановить шаг и согласовать расширение списка.
2. Переиспользовать текущие Coil, ShimmerBox, ProtoLog, поведение `ProtoAppState` и токены контракта. TSX-адаптер принимает управление единственным путём: на Home `ProtoAppState` выбирает целевой ID из навигации, Compose-зона материализует и даёт реальный фокус. В callback после фиксации кадра записывать маркер. OK вызывает `openDetails` один раз. Строка и карточка ключуются отдельно. Начальный скелет и сбои ресурсов воспроизводимы через тестовые данные и задержку сервера.
3. Подключить Node plugin 7.1.0 и generated Kotlin source только к flavor `tsx`; отдельные outputs на вариант. Собрать и повторить сборку для проверки UP-TO-DATE. Проверить APK на отсутствие исходных TS/JS-экранов, JS-движка и загрузки экрана через WebView. Сравнить обе сборки с одинаковыми настройками R8 и ABI.

```sh
experiments/ui-proto/compose/gradlew -p experiments/ui-proto/compose assembleReferenceRelease assembleTsxRelease
experiments/ui-proto/compose/gradlew -p experiments/ui-proto/compose assembleTsxRelease
```

Приёмка — release APK для обоих package IDs, генерация видна как зависимость компиляции только у tsx, успешный повтор без изменений. Стоп — две безрезультатные попытки регистрации generated source или несовместимость с Compose plugin, приложить команду и ошибку; ручной Kotlin-экран с именем generated приёмку не проходит.

### 8.3. DOM, сценарный и визуальный gate

Изменить `experiments/ui-proto/web/{package.json,tsconfig.json,vite.config.ts,src/app.tsx}`. Добавить `experiments/ui-proto/web/src/tsx/{HomeEntry.tsx,bindings.tsx,focus.ts,home.css}`. Если нужен отдельный ignore для `web/build/`, добавить `experiments/ui-proto/web/.gitignore`. Будущий отчёт — `experiments/ui-proto/tsx/REPORT.md`, снимки — `experiments/ui-proto/results/visual/{mockup-home,tsx-compose-home,tsx-dom-home}.png`; журналы измерений отдельно от коммита.

1. Скрипт `build:tsx` вызывает генерацию DOM в `web/build/tsx/`, `tsc --noEmit` через TS config, включающий generated import, затем `vite build --mode tsx --outDir dist-tsx`. В Vite alias `@proto-home` в обычной сборке ведёт в `src/screens/home.tsx`, в `tsx` — в `src/tsx/HomeEntry.tsx`, сигнатуры общего входа совместимы. Подключить загрузку и ошибку к сгенерированным ветвям главной в TSX-режиме. Для этого маршрута nav хоста и scope DOM должны иметь одного владельца обработки клавиши: существующий listener передаёт нормализованное событие адаптеру, следующий обработчик не запускается. Стрелки и Back при деталях/плеере остаются в текущем хосте. Из текущего `home.tsx` переиспользовать геометрию окна, настройки hero и кеша, фокус перенести на реальные кнопки.
2. Запустить в двух терминалах сервер и preview. Для сравнения открыть URL с `?baseUrl=http://127.0.0.1:8765/`. Снять эталон и DOM на 1920×1080. Для Android использовать общий `tv34` только в будущей задаче: проверить `adb devices`, занятый AVD не дублировать. Устанавливать APK только на выделенный для теста serial. Захватить загрузку, r0i0, край ряда, раскрытый rail, возврат из деталей и длинный заголовок; для первого READY должны быть реально видны декодированные постеры видимой части первого ряда. Зафиксировать позиции и размеры, эффекты, трассу ID и метки `READY home`, `FOCUS …`, `BACK home …`. После скриншотов выдать координатору путь к отчёту.
3. После прохождения визуального gate координатор выполняет парное измерение на том же ТВ с одной версией фикстуры. Эмулятор годится для smoke, цифры физического ТВ из него не выводятся. Контроль — reference release из той же ветки. Три сценария на Home должны завершаться одинаково: глубоко в ряду, переход между рядами с возвратом, rail → Back. Если порог `7` нарушен, приложить diff дерева/слоёв и размеры окон; миграцию не начинать. Если нет реальной фикстуры или аппаратного окна, закрыть работу спайка с пометкой «замер не проверено» и передать координатору требуемый прогон.

Команды из корня. `TV_PROTO_SERIAL` и `TV_PROTO_BASE_URL` задаёт координатор для физического ТВ, `TV34_SERIAL` — выделенный adb serial эмулятора. В каждой строке установку и захват вести только для указанного эмулятора. `measure.py` очищает данные тестовых пакетов для cold run.

```sh
python3 experiments/ui-proto/fixture/gen.py
python3 experiments/ui-proto/fixture/serve.py
pnpm --dir experiments/ui-proto/web install --frozen-lockfile
pnpm --dir experiments/ui-proto/web build:tsx
pnpm --dir experiments/ui-proto/web preview --outDir dist-tsx --host 127.0.0.1
mkdir -p experiments/ui-proto/results/visual
google-chrome --headless --window-size=1920,1080 --screenshot=experiments/ui-proto/results/visual/mockup-home.png docs/design/design/screens/home.html
adb devices
adb -s "$TV34_SERIAL" install -r experiments/ui-proto/compose/build/outputs/apk/tsx/release/compose-tsx-release.apk
adb -s "$TV34_SERIAL" shell am start -W -n app.plasmatv.proto.tsx/app.plasmatv.proto.compose.MainActivity --es baseUrl http://10.0.2.2:8765/
adb -s "$TV34_SERIAL" exec-out screencap -p > experiments/ui-proto/results/visual/tsx-compose-home.png
python3 experiments/ui-proto/measure/measure.py --serial "$TV_PROTO_SERIAL" --package app.plasmatv.proto.compose --activity app.plasmatv.proto.compose/.MainActivity --base-url "$TV_PROTO_BASE_URL" --runs 10 --warm-runs 10 --out experiments/ui-proto/results/tsx-reference
python3 experiments/ui-proto/measure/measure.py --serial "$TV_PROTO_SERIAL" --package app.plasmatv.proto.tsx --activity app.plasmatv.proto.tsx/app.plasmatv.proto.compose.MainActivity --base-url "$TV_PROTO_BASE_URL" --runs 10 --warm-runs 10 --out experiments/ui-proto/results/tsx-generated
```

Перед физическим прогоном установить соответствующие release APK и проверить, что инструмент выбрал режим и пакет нужной сборки. Имя APK в smoke-команде — ожидаемое для standalone Gradle, сверить с `output-metadata.json` после сборки; ожидаемое имя activity берётся из существующего манифеста. DOM screenshot сохранить через браузер после READY, сервер и экземпляр эмулятора, запущенные для спайка, завершить после прогона. Приёмка всего спайка — один TSX, два собираемых артефакта, снимки и сценарии, отчёт с замерами или отмеченными пробелами. За пределами спайка остаётся приёмка на Tizen/webOS.

## 9. Миграция приложения

1. **Главная.** Подключить сгенерированный composable как альтернативную реализацию существующего маршрута внутри `PlasmaShell`. Оба пути получают одну модель и один набор событий от `HomeViewModel`. Сначала перенести один ряд и статический hero, затем смену героя, динамические ряды, Continue, повторы и восстановление. Нативный переключатель реализации на маршрут позволяет сверять и откатывать отдельный экран без перенастройки хранилища.
2. **Детали.** Порт проецирует существующую модель, действия проходят в текущую навигацию и автовыбор. Сначала фильм и описание, затем сезон/серия и похожие. Сравнить возврат из раздач/плеера, профильные отметки, длинный заголовок и описание. Передавать отдельно ID каталога, серии, раздачи и файла.
3. **Поиск.** Сначала результаты и история с keyed grid, затем адаптер редактора, голосового ввода и телефонной подсказки. Проверить сохранение колонки, редактирование, переподключение телефона, отмену старой выдачи при смене профиля/языка.
4. **Настройки.** Начать с пассивных строк «О приложении», затем перенести вложенные разделы, редакторы и панели. Авторизация, проверка серверов и обязательные модалки используют существующие контроллеры и хост. Для каждого типа панели проверить фокус и отмену.
5. **Плеер.** По очереди перенести информационный слой, контролы, seek и панели. Воспроизведение, native surface, состояние медиа, переключение источников и маршруты остаются у playback-хоста. Проверка поверх видео включает позицию, Back, скрытие по бездействию, треки, подготовку/ошибку и переход следующей серии. Аппаратные свойства → A02, не проверено в этом исследовании.
6. **После каждого маршрута.** Подтвердить unit/compile, фокус и визуал на `tv34`, бюджеты [UI performance](../27-ui-performance.md), локализацию RU/EN и доступность. Ручной Compose соседних маршрутов может работать с generated-экраном через ту же оболочку, те же запросы восстановления и те же view models. Риски — расхождение переходов между соседними областями, раздвоение токенов и моделей, рассеянные исключения в генераторе. При новой потребности сначала расширяется адаптер существующего механизма, затем типизированный примитив с тестом на обе цели. Смешивание ID и повторная реализация бизнес-правил на TS исключаются контрактом порта. Изменения реестра решений, индекса исследований, дорожной карты и реестра общих компонентов потребуются по мере принятия эксперимента/реализации, отдельными задачами.

## Открытые вопросы

- **Q1.** Проверить работу закреплённого TS Compiler API, Android generated source API, ktlint и карт в Vite/Solid, а также кеширование без привязки к машине. Всё это не проверено сборкой.
- **Q2.** Какие поколения Tizen/webOS поддерживаем и как на них размещается ядро? Проверить доступность native video/DRM, нормализацию кнопок, доступность и набор CSS/JS, включая реальную поддержку выбранной версии Solid. Успех DOM в браузере или Android-оболочке эту поставку не подтверждает.
- **Q3.** Согласовать окно DOM для переменных размеров при разворачивании постера и фокусного списка с динамическими строками. Сначала измерить перетоки/потери фокуса при смене геометрии и догрузке на целевых ТВ.
- **Q4.** Проверить, какая гранулярность порта и структурного переиспользования снимков удерживает бюджет на ленте и поверх видео. Аппаратные замеры сгенерированного UI не проверены.
- **Q5.** Навигация и ввод переходят в общий слой: требование владельца от 2026-12-19. Экраны объявляют намерения: открыть, назад, переместиться, прокрутить. Адаптеры ввода на каждую платформу переводят в них:
  - D-pad и клавиатуру на ТВ — фокус, запоминание колонки, восстановление;
  - мышь на десктопе — наведение, клик, колесо;
  - касания на смартфоне — тап, свайп, инерционная прокрутка.

  В пробной версии 199e логика фокуса осталась в ручном Kotlin-хосте.
- **Q6.** Требование владельца от 2026-12-19: TSX описывает всю разметку, а не готовые блоки. Это небольшой набор базовых элементов плюс подмножество CSS-свойств, которые компилируются под каждую платформу:
  - DOM: CSS выводится как есть;
  - Compose: свойства становятся модификаторами, плюс собственный flex-`Layout` там, где `Row`/`Column` ведут себя иначе.

  Блоки Plasma (карточка, рельс, герой) становятся TSX-компонентами из этой разметки, а не примитивами компилятора. Остаётся решить:
  - точное подмножество CSS;
  - псевдосостояния (`:focus` / `:hover` / `:active`), связанные с адаптерами ввода из Q5;
  - виртуализированные списки как отдельный базовый элемент.
