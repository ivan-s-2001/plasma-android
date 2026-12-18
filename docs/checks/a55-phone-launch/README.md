# A55: экраны телефона «поиск → карточка → раздача → серия → ТВ»

Дата: 2026-11-30. Задача: [A15-6](../../agents/tasks/A15-6.md). Всё проверено **на mock** в headless Chrome на хосте; с ТВ (`tv34`) не проверялось: A51–A52 не в `main`.

## Что сделано

- `remote-web/src/screens/{pair,search,details,releases,episodes}/`: экран и логика (контроллеры без Solid, под vitest).
- `remote-web/src/components/`: общие компоненты, вызовы команд и операций, блокировка запуска, прокрутка по истории, форматы.
- `remote-web/mock/`: сценарии `demo, empty, error, long, slow, unpaired, noprofile, offline`.

Mock со сценариями (без `MOCK_SCENARIO` работает прежний mock A54):

```sh
MOCK=1 MOCK_SCENARIO=demo pnpm --dir remote-web exec vite --host 127.0.0.1 --port 5197 --strictPort
curl 'http://127.0.0.1:5197/__mock/scenario?name=empty'   # переключение на ходу
curl 'http://127.0.0.1:5197/__mock/profile'               # «на ТВ сменили профиль»
```

Код сопряжения mock — `123456`, QR — `/#pair=mock-token`.

## Решения координатора 2026-11-30

1. `POST /api/pair`: тело `{code}` или `{token}`, без CSRF; успех — 200 + JSON-объект + cookie; CSRF — из `GET /api/state`; ошибки `{id: null, error}`, `RATE_LIMITED` — лимит, прочие 4xx — неверный код. «Код обновлён на ТВ» — после 8 неудач по счётчику телефона или при `RATE_LIMITED`. Передачу A51 координатор взял на себя.
2. Подпись автовыбора — общая «Раздача подберётся сама по настройкам ТВ»; поле протокола — отдельной задачей.
3. При тексте поиска остаются только «Фильмы / Сериалы»; жанр и сортировка — у `catalog.browse`.

## Проверки

Прогон 2026-11-30 19:19–19:21, из корня worktree.

| Команда | Код | Время | Результат |
| --- | --- | --- | --- |
| `pnpm --dir remote-web install --frozen-lockfile` | 0 | < 1 с | lockfile не менялся |
| `pnpm --dir remote-web test` | 0 | 11 с | 17 файлов, 249 тестов (до задачи 159) |
| `pnpm --dir remote-web build` | 0 | < 1 с | `tsc` + `vite build` |
| `./gradlew :app-tv:assembleDebug` | 0 | 2 с (до этого полный — 33 с) | `BUILD SUCCESSFUL`, в APK тот же JS, что в сборке |
| `node docs/checks/a55-phone-launch/shoot.mjs` | 0 | 53 с | 58 из 58, консоль чистая ([results.json](results.json)) |
| `node docs/checks/a55-phone-launch/compare.mjs` | 0 | 14 с | 51 элемент, вне ±4 pt — 0 ([compare.md](compare.md)) |
| `node docs/checks/a55-phone-launch/production.mjs` | 0 | 3 с | бандл под строгим CSP: путь до запуска, нет нарушений ([production.json](production.json)) |

Скрипты берут Chrome из `/usr/bin/google-chrome-stable` (переменная `CHROME`), версия 158.0.8127.88. Node 24.15.0, pnpm 12.5.1, solid-js 2.0.4, `@solidjs/vite-plugin` 3.0.1, Vite 8.4.0, TypeScript 7.0.2, Vitest 5.1.2, JDK 21.0.13.

Тест бюджета `catalog.*` проверен мутацией: со старыми 10 с он падает (5 из 5).

## Правки по ревью W8 (2026-11-30)

Основание: [ревью W8 / A55](../../agents/reviews/W8-a55.md).

| Находка | Исправление | Тесты |
| --- | --- | --- |
| P1: смена профиля не отменяла отложенный запуск | Команда и цепочка (`api.pin()`) привязаны к epoch, профилю и ревизии: после смены ничего не отправляется, не опрашивается и не возвращается. Поздний ответ не пишется в очищенный кеш (`cacheOwner`). Запуск привязан к той же сессии; любая перемонтировка оболочки его отменяет и освобождает кнопки. При смене профиля — сообщение «Профиль на ТВ сменился. Повторите действие» | `ownership.test.ts`; в браузере два прогона смены профиля во время `releases.files` ([снимок](profile-switched-while-launching.png)) |
| P2: ключи кеша только по `releaseId` | `files`, `release`, `episodes` и блокировка кнопки — по `mediaKey` + `sourceId` + `releaseId` | коллизии в `releases/logic.test.ts`, `episodes/logic.test.ts` |
| P2: лимит 150 с не по времени | Срок по `performance.now()`; `client.operation` получает остаток и обрывает текущий запрос вместе с повтором | фейковые часы в `api.test.ts`, `client-budget.test.ts` |
| Мелкое: Tab уходит из нижнего листа | Tab и Shift+Tab ходят по строкам листа | в браузере |

Не сделано (каждое больше 10 строк или требует решения):

- Шрифты 500/600: WOFF2 с subset Latin/Cyrillic требует нового инструмента сборки и повторного замера APK; отказ от одного начертания — согласования дизайна.
- `inert` для фона под нижним листом не добавлен: клавиатура уже не выходит из листа, для экранного диктора остаётся `aria-modal`.
- XSS по ревью не найден — менять нечего. Заголовки CSP настоящего сервера — A51.
- Повтор `catalog.*` после 70 с (всего около 140 с) — прежняя политика клиента, не менялась.

Прогон 2026-11-30 19:57–19:59, коды 0: `pnpm --dir remote-web test` — 18 файлов, 273 теста, 15 с; `pnpm --dir remote-web build`; `./gradlew :app-tv:assembleDebug` — `BUILD SUCCESSFUL`, 29 с; `shoot.mjs` — 65 из 65, 154 с, консоль чистая; `compare.mjs` — 51 элемент, вне ±4 pt — 0; `production.mjs` — без нарушений CSP. Мутации на копии каталога (возврат каждого дефекта: без привязки к сессии, без владения кешем, ключ по `releaseId`, срок по паузам, запрос без остатка) роняют новые тесты. `./gradlew test` и `lintDebug` не запускались: Kotlin не менялся; `tv34` не использовался.

## Экран → снимок → расхождения с макетом

Макет рисует статусную полосу 44 pt. В снимках она имитирована переменной `--safe-top: 44px`; в обычном браузере она 0, и всё стоит на 44 pt выше ([снимок без неё, 360 pt](details-360-no-inset.png)).

| Экран | Снимки | Δ размеров | Видимые расхождения |
| --- | --- | --- | --- |
| Сопряжение | [рядом](compare-pair.png), [пусто](pair-empty.png), [неверный код](pair-wrong.png), [код обновлён](pair-rotated.png), [QR не подошёл](pair-qr-failed.png) | до 3 pt (высота ячеек 64 против 67: в макете рамка снаружи) | Текст ошибки между ячейками и подсказкой (в макете состояния нет) |
| Поиск | [рядом](compare-search.png), [запрос](search-query.png), [сортировка](search-sort-sheet.png), [пусто](empty-search.png), [ошибка](error-search.png), [длинные, 360](long-search-360.png) | до 1,8 pt (аватар) | При тексте нет чипов жанра и сортировки (решение 3); «TMDB 8.4» с точкой (DS 4), в макете запятая; значок выбранной вкладки залит (DS 8.16), в макете контур |
| Карточка | [рядом](compare-details.png), [сериал](details-series.png), [серии](details-series-episodes.png), [длинное](long-details.png), [ошибка запуска](error-launch-toast.png), [EN](details-en.png) | 0 pt | Общая подпись автовыбора (решение 2) |
| Раздачи | [рядом](compare-releases.png), [все](releases.png), [сериал](releases-series.png), [прогресс](slow-releases.png), [чтение файлов](slow-release-files.png), [пусто](empty-releases.png), [ошибка](error-releases.png), [длинные](long-releases.png) | 0 pt внутри карточек; список на 92 pt выше | Нет баннера «jac-red.ru не ответил» (A22, в протоколе нет поля); подзаголовок без сервера (спека A15-6, DS 8.16); IMAX акцентный (DS 8.6), в макете нейтральный; чип источника с шевроном, но без листа до A22 |
| Серии в раздаче | [рядом](compare-episodes.png), [снимок](episodes.png), [файлы фильма](episodes-film-files.png), [пусто](empty-episodes.png), [ошибка](error-episodes.png), [длинные](long-episodes.png) | 0 pt | Файлы без серии — раздел «Другие файлы»; у фильма из нескольких файлов заголовок «Файлы в раздаче» |

Прочее: [нет связи, данные на экране](offline-search.png), [карточка без связи](offline-details.png), [открытие без ТВ](offline-start.png), [нет профиля](no-profile.png), [после запуска](now-after-launch.png) (заглушка A54).

## Изменения вне каталогов A55

| Файл | Что и почему |
| --- | --- |
| `remote-web/src/client.ts` | бюджет `catalog.*` 70 с вместо 10 с: ТВ ждёт TMDB до 60 с (замечание ревью из задания) |
| `remote-web/src/main.tsx` | подключение экранов к оболочке; выбор языка остался только на заглушке «Настройки» |
| `remote-web/src/style.css`, `src/fonts/` | шапка и вкладки переехали в `components/ui.css`; добавлены Inter 500/600 (копии из `:ui:design`, DS 4) — плюс ≈ 534 КБ сжатыми в APK |
| `remote-web/scripts/mock.ts` | 3 строки: при `MOCK_SCENARIO` — сервер из `mock/` |

## Не проверено и риски

- Сквозной путь с сервером ТВ и `tv34` — после merge A51–A52. Android Chrome, iOS Safari, настоящая клавиатура, меню вставки и автозаполнение кода — → A02, не проверено.
- `./gradlew test` и `lintDebug` не запускались: Kotlin не менялся. Побайтовая повторяемость веб-сборки (A54) не перепроверялась.
- Контракт `POST /api/pair` пока записан только здесь и в `screens/pair/logic.ts`: в спеку 15 его должен внести A51.
- Телефон уходит на «Сейчас», как только ТВ принял `play.*`. Если подготовка потом упала, это покажет только экран A56 (`preparationOperation`); заглушка A54 — не покажет.
- Черновик A52 (ветка `contributor/w6-a52`, не в `main`): `tags` пустые (телефон строит теги из `quality`/`voices`); `sourceId` раздачи — ID провайдера. Если он не совпадёт с ID сервера из `search.servers.list`, чип покажет «Авто» без имени.
- Переносы длинных русских слов сделаны мягкими дефисами по упрощённым правилам слогов: на настольном Linux-Chrome нет русского словаря переносов.
