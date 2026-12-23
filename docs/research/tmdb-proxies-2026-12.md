# Публичные зеркала TMDB API и изображений, рабочие из России (исследование 2026-12)

> **Архив.** Исторический документ от 2026-12-19. Не нормативен: действующие правила — [поиск раздач: переключение серверов](../32-search-plan.md) (паттерн списка серверов с переключением, по образцу которого предлагается фолловер TMDB). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

Задача 200 (только документы, код приложения не менялся). Повод: каталог TMDB не работает у пользователей из России — `api.themoviedb.org` / `image.tmdb.org` блокируются или троттлятся. Цель исследования: точные адреса зеркал RU-сообщества, проверка доступности, риски и рекомендуемый дизайн фолловера.

## 1. Контекст: как устроен наш провайдер

- [TmdbCatalogProvider.kt](../../legacy/providers/catalog/tmdb/src/main/kotlin/app/plasmatv/providers/catalog/tmdb/TmdbCatalogProvider.kt): `TmdbConfig` строит URL от `apiBaseUrl` (по умолчанию `https://api.themoviedb.org/3/`) и `imageBaseUrl` (по умолчанию `https://image.tmdb.org/t/p/`); ключ v3 идёт в query-параметре `api_key`, v4-токен — в заголовке `Authorization: Bearer` (строки 399–412).
- Уже есть поле `proxyUrl`: при его заполнении оба базовых адреса выводятся из одного прокси-хоста (`<proxy>/3/` и `<proxy>/t/p/`, строки 53–61; тест [TmdbProxyTest.kt](../../legacy/providers/catalog/tmdb/src/test/kotlin/app/plasmatv/providers/catalog/tmdb/TmdbProxyTest.kt)).
- Ошибки 401/404/429 (`Retry-After`) и таймауты уже мапятся в `CatalogError` (строки 415–436); URL с ключом не сохраняется как текст исключения (строки 433–436).
- TMDB сам блокирует запросы из России и Беларуси: сотрудник TMDB на форуме 2025-03-03 — [обсуждение «Domains blocked in some countries»](https://www.themoviedb.org/talk/67c21908104765853253ae0b) (сама страница с этой машины отдала 403; цитата по [обзору amodb.dev](https://amodb.dev/ru/tmdb-api-alternative), прочитано 2026-12-19). Для Индии (провайдеры Jio/Airtel) TMDB советует зеркало `api.tmdb.org`, смену DNS или VPN — сотрудник TMDB 2025-05-15, [ветка форума](https://www.themoviedb.org/talk/6825890ee4cbb41e170a7f6f) (цитата там же, amodb.dev).
- Дополнительно сообщают о подмене DNS провайдерами (`api.themoviedb.org` резолвится в `127.0.0.1`): [Habr 712180](https://habr.com/ru/articles/712180) (статические записи в hosts), [4pda, тема Kodi 359930](https://4pda.to/forum/index.php?showtopic=359930) (сообщения 2024–2026).

## 2. Методика проверки

- **2026-12-19**, машина разработки, **не российская сеть**: результаты НЕ доказывают работу хостов из России; помечено «не проверено из РФ» там, где это важно.
- API-хосты: `curl -sS -o /dev/null -w '%{http_code} %{time_total}'` на `/3/configuration` **без нашего ключа**; для проверки пропускной способности — один фиктивный ключ `000…0` (32 нуля, не секрет).
- Image-хосты: один публичный путь постера `/t/p/w92/o31KZEt6ubk1RaaipRGKvCnLdVT.jpg` (путь из [gist DeMoN288](https://gist.github.com/DeMoN288/0afbcda2c32a8264f60d5126532a3017), `FALLBACK_POSTER`).
- HTTPS-валидность: косвенно — curl проверяет сертификат по умолчанию; все хосты с ответом 200/401 отдали HTTP/2 с валидным TLS.
- Наш TMDB-ключ не отправлялся ни одному третьему хосту; `local.properties` не читался.

## 3. Сводная таблица найденных хостов

### 3.1 API-хосты (проверка `/3/configuration`, 2026-12-19)

| Хост | Код, время | Кто/откуда | Источник | Заметки |
| --- | --- | --- | --- | --- |
| `api.themoviedb.org` | 401, 1,26 с | TMDB, официальный | [developer.themoviedb.org](https://developer.themoviedb.org/docs/getting-started) | 401 без ключа — норма; сам TMDB режет RU/BY (см. §1) |
| `api.tmdb.org` | 401, 0,51 с | TMDB, собственный альтернативный хост | [ветка форума TMDB 6825890e](https://www.themoviedb.org/talk/6825890ee4cbb41e170a7f6f) (через [amodb.dev](https://amodb.dev/ru/tmdb-api-alternative)) | `/3/movie/550` без ключа → 401, поведение как у основного; из РФ — не проверено |
| `apitmdb.cub.best` | 401, 0,14 с | CUB (экосистема Lampa), `cub_mirrors` в [lampa-source manifest.js](https://github.com/yumata/lampa-source/blob/main/src/core/manifest.js) v3.5.3 | [proxy.js](https://github.com/yumata/lampa-source/blob/main/src/core/tmdb/proxy.js) v1.0.6 | Прозрачный реверс-прокси `/3/...`; Lampa включает его автоматически при регионе RU/BY |
| `apitmdb.cub.black` | 401, 1,45 с | CUB, домен региона RU (`cub_site` в том же manifest.js) | там же | Lampa 3.4.8+ для RU использует именно его (lampa.help, §4) |
| `apitmdb.cubnotrip.top` | 401, 0,38 с | CUB, третье актуальное зеркало (manifest.js `cub_mirrors`) | там же | Запасной вариант |
| `apitmdb.cub.red` | 401, 0,28 с | CUB, устаревшее зеркало (manifest.js `old_mirrors`) | [drunken_navigation/tmdb-proxy](https://github.com/martian-lab/drunken_navigation/blob/master/tmdb-proxy) v1.0.3 использует его как фолбэк | Отвечает, но статус «старый» |
| `apitmdb.durex.monster` | 000, 0,39 с | CUB (manifest.js `cub_mirrors`) | там же | Не отвечает с этой машины (ошибка соединения) |
| `lampa.byskaz.ru` | 000, 0,14 с | Lampa-сообщество | [proxy.js](https://github.com/yumata/lampa-source/blob/main/src/core/tmdb/proxy.js) `path_api_backup` | Мёртв: [gist DeMoN288](https://gist.github.com/DeMoN288/0afbcda2c32a8264f60d5126532a3017) (2026-08-20: «не отвечал») — подтверждено |
| `tmdb-api.rootu.top` | 000 (таймаут 10 с) | Плагин [plugin.rootu.top/tmdb.js](https://plugin.rootu.top/tmdb.js) (HTTP 200, 935 байт; сам плагин отвечает) | плагин | DNS резолвится (94.142.138.224), соединение не устанавливается |
| `numprx.307407.xyz` (прямой HTTPS `/3/`) | 000, 0,31 с; `http://` → 301 | 4pda-сообщество | [4pda тема 889960](https://4pda.to/forum?showtopic=889960&st=37540); [cash94/numproxy.txt](https://raw.githubusercontent.com/cash94/cash94.github.io/main/numproxy.txt) | Это НЕ реверс-прокси: см. строку ниже |
| `numprx.307407.xyz:39999` как HTTP-прокси | через него `api.themoviedb.org/3/configuration` → 401, 0,44 с | там же | там же | HTTP-форвард-прокси (CONNECT-туннель): тело 401 совпадает с ответом TMDB — TLS сквозной, ключ оператору не виден |

### 3.2 Image-хосты (проверка постера `/t/p/w92/o31KZEt6ubk1RaaipRGKvCnLdVT.jpg`, 2026-12-19)

| Хост | Код, время, размер | Кто/откуда | Источник | Заметки |
| --- | --- | --- | --- | --- |
| `image.tmdb.org` | 200, 1,47 с, 4856 байт | TMDB, официальный | developer.themoviedb.org | Базовый хост |
| `imagetmdb.com` | 200, 0,22 с, 4856 байт | CUB/Lampa; **дефолт TorrServer для RU-пользователей** (`ImageURLRu` в [btsets.go](https://github.com/YouROK/TorrServer/blob/master/server/settings/btsets.go)) | [proxy.js](https://github.com/yumata/lampa-source/blob/main/src/core/tmdb/proxy.js) v1.0.6 | Drop-in: тот же путь `/t/p/...`; HTTPS HTTP/2 валиден |
| `nl.imagetmdb.com` | 200, 0,30 с, 4856 байт | Lampa (региональное зеркало) | там же | Drop-in |
| `de.imagetmdb.com` | 000 (ошибка TCP-соединения) | Lampa (региональное зеркало) | там же | Не отвечает с этой машины |
| `pl.imagetmdb.com` | 200, 0,43 с, 4856 байт | Lampa (региональное зеркало) | там же | Drop-in |
| `imagetmdb.cub.best` | 200, 0,26 с, 4856 байт | CUB (премиум-зеркало в Lampa: `imagetmdb.<cub_domain>` для premium-аккаунтов, proxy.js) | там же | Drop-in; для премиум-аккаунтов CUB |
| `images.tmdb.org` | 200, 0,86 с | TMDB (второй хост изображений из списка hosts-обхода) | [Habr 712180](https://habr.com/ru/articles/712180) | Отвечает |
| `lampa.byskaz.ru/tmdb/img/` | 000 | Lampa-сообщество | [proxy.js](https://github.com/yumata/lampa-source/blob/main/src/core/tmdb/proxy.js) (`lampa.byskaz.ru/tmdb/img/`) | Мёртв, подтверждено |
| `tmdb-img.rootu.top` | 000 (таймаут 10 с) | Плагин [plugin.rootu.top/tmdb.js](https://plugin.rootu.top/tmdb.js) | плагин | Не отвечает с этой машины |
| `wsrv.nl` (`?url=image.tmdb.org/...`) | 200, 0,24 с, 3851 байт | Публичный ресайзер [wsrv.nl](https://wsrv.nl) | [SKILL-заметка по Lampa-зеркалам](https://raw.githubusercontent.com/NeverSight/skills_feed/refs/heads/main/data/skills-md/dbobkov245-source/pwa-torserve/resilience-core/SKILL.md) (упоминает WSRV как последний резерв) | **Перекодирует** изображение (размер отличается от оригинала) — потеря качества; не drop-in пути |
| `images.weserv.nl` (тот же сервис) | 200, 0,15 с, 3851 байт | [weserv.nl](https://images.weserv.nl) | там же | То же перекодирование |
| `apitmdb.cub.best/t/p/...` | 404 | — | замер | API-прокси CUB **не отдаёт картинки** — важно для дизайна (§6) |

### 3.3 Прочие найденные варианты (без проверки доступности)

- **Lampac TmdbProxy** — самохостящийся кеш-прокси: маршруты `/tmdb/api/{*suffix}`, `/tmdb/img/{*suffix}`, кеш 1440/4320 минут, порт 9118; [документация модуля](https://docs.lampac.dev/modules/tmdb-proxy), [репозиторий lampac-nextgen/lampac](https://github.com/lampac-nextgen/lampac). Сервер ходит в TMDB со своего IP — если сервер в России, TMDB его заблокирует так же; VPS за границей снимает проблему.
- **Cloudflare Worker-реверс-прокси (примеры)**: [MakkaPakka518/tmdb-proxy](https://github.com/MakkaPakka518/tmdb-proxy) (для Китая; путь+query транзитом в `api.themoviedb.org`, CORS-заголовки), [chervontsev/tmdb-proxy](https://github.com/chervontsev/tmdb-proxy), [qqcomeup/CF-TMDB-Proxy-](https://github.com/qqcomeup/CF-TMDB-Proxy-).
- **amodb.dev** — платный TMDB-совместимый API (пути и JSON v3, `api.amodb.dev/3`, изображения `img.amodb.dev`, $5,19–7,19/мес, лимиты 20–120 запросов/мин): [страница сравнения](https://amodb.dev/ru/tmdb-api-alternative). Это не зеркало, а замена провайдера; наш ключ туда не передаётся, нужен свой.
- **DNS-обход для пользователей** (статические записи hosts / DoH / DNS 1.1.1.1, 94.140.14.14): [Habr 712180](https://habr.com/ru/articles/712180), [lampa.help: белые постеры](https://lampa.help/posts/fix-lampa-posters-white-squares) (2026-09-20, обновлено 2026-11-14), [4pda 359930](https://4pda.to/forum/index.php?showtopic=359930). Это настройка пользователя, не адрес приложения; помогает только при DNS-подмене, не при блокировке по IP/SNI.
- **Статус-монитор**: [lampa.help/tools/server-status](https://lampa.help/tools/server-status) (ревидия 2026-12-12) — сторонний мониторинг, включая `api.themoviedb.org`, `image.tmdb.org`, CUB-домены; как источник данных для фолловера — только как справочный, не нормативный.

## 4. Проверка ключей: кто видит наш ключ

- **`apitmdb.*` — прозрачные.** `/3/configuration` без ключа → 401 с телом TMDB `{"status_code":7,"status_message":"Invalid API key: ..."}`; с фиктивным ключом → тот же 401-ответ TMDB. Вывод: прокси транзитом пересылает запрос с нашим `api_key` и отдаёт ответ TMDB; своего ключа не подставляет. **Наш ключ виден оператору прокси** (и в URL-запросе). Lampa дополнительно добавляет к прокси-запросам `email=<почта аккаунта CUB>` ([drunken_navigation/tmdb-proxy](https://github.com/martian-lab/drunken_navigation/blob/master/tmdb-proxy), [proxy.js](https://github.com/yumata/lampa-source/blob/main/src/core/tmdb/proxy.js)) — то есть оператор CUB видит, кто и что запрашивает.
- **`numprx.307407.xyz:39999` — сквозной TLS.** Через HTTP-прокси `api.themoviedb.org/3/configuration` → 401 с тем же телом TMDB: это CONNECT-туннель, оператор видит только домен и IP цели, не запрос и не ключ.
- **`api.tmdb.org`** — 401 без ключа, тело TMDB: собственный хост TMDB, ключ не подставляется (проверено только без ключа; с нашим ключом — не проверено, ключ третьим сторонам не отправлялся).
- **Премиум-зеркала CUB** (`imagetmdb.<cub_domain>`): в Lampa доступны только premium-аккаунтам; для нас не применимы (нет аккаунта CUB).
- **Конфликт источников:** [gist DeMoN288](https://gist.github.com/DeMoN288/0afbcda2c32a8264f60d5126532a3017) (2026-08-20) утверждает «живых публичных API-зеркал нет: apitmdb.* не отвечают». Замер 2026-12-19: `apitmdb.cub.best/black/cubnotrip.top/cub.red` отвечают 401. Либо зеркал не было в августе, либо замер автора был из российской сети и TMDB/CUB его отфильтровали — **из РФ не проверено**.

## 5. Короткий список для фолловера (ранжирование)

Критерии: HTTPS-валидность, прозрачность (нет подмены ключа), возраст хоста, подтверждение в RU-сообществе.

**API (по порядку перебора):**

1. `api.themoviedb.org` — прямой путь; работает, пока TMDB не заблокировал (RU/BY — блокируется самим TMDB, 2025-03-03).
2. `api.tmdb.org` — собственный альтернативный хост TMDB; отвечает (401 без ключа — штатное поведение); из РФ — не проверено.
3. `apitmdb.cub.black` — дефолт Lampa для региона RU; прозрачный; отвечает с этой машины.
4. `apitmdb.cub.best` — основное зеркало CUB; прозрачный; самый быстрый ответ замера (0,14 с); из РФ — не проверено.
5. `apitmdb.cubnotrip.top` — третье актуальное зеркало CUB; отвечает.
6. `numprx.307407.xyz:39999` (HTTP-прокси) — единственный вариант, где наш ключ не виден оператору; отвечает через туннель; но: неизвестный оператор, единая точка отказа, требует поддержки прокси в HTTP-клиенте (OkHttp `.proxy()`), из РФ — не проверено.

**Из списка исключены:** `apitmdb.durex.monster` (не отвечает), `lampa.byskaz.ru` (мёртв, подтверждено двумя источниками), `tmdb-api.rootu.top` / `tmdb-img.rootu.top` (таймаут), `apitmdb.cub.red` (устаревший по manifest.js Lampa, отвечает — можно держать как последний резерв).

**Изображения (по порядку):**

1. `image.tmdb.org` — прямой путь.
2. `imagetmdb.com` — дефолт TorrServer для RU, самый быстрый ответ замера, drop-in путь, HTTPS валиден.
3. `nl.imagetmdb.com`, `pl.imagetmdb.com` — региональные зеркала Lampa, отвечают.
4. `images.tmdb.org` — второй хост TMDB, отвечает.
5. `wsrv.nl` / `images.weserv.nl` — только как последний резерв: перекодируют изображение (потеря качества), путь не drop-in (нужен шаблон `?url=...`).

`de.imagetmdb.com` не включён (не отвечает). `imagetmdb.cub.best` — только для премиум-аккаунтов CUB, не включён.

## 6. Риски и рекомендуемый дизайн

| Риск | Что делает провайдер/оператор | Что делаем мы |
| --- | --- | --- |
| Прокси видит наш API-ключ и запросы | `apitmdb.*` получает `api_key` и (в Lampa) `email` пользователя | Никогда не отправлять ключ хостам, которые подставляют свой ключ (проверка: `/3/configuration` с фиктивным ключом — ответ должен совпадать с TMDB 401); список хостов — только наш, обновляется с APK (как JacRed, [32-search-plan.md](../32-search-plan.md)); по возможности — форвард-прокси со сквозным TLS (образец `numprx`) |
| Прокси может изменить ответ | Подмена JSON, заглушки, кеш с устаревшими данными | Валидация формы ответа: проба `/3/configuration` с проверкой `images.base_url` (приём из [gist DeMoN288](https://gist.github.com/DeMoN288/0afbcda2c32a8264f60d5126532a3017) — «честная проба», а не любой 200); существующий `kotlinx.serialization`-парсинг уже отсекает мусор; при расхождении формы — следующий хост |
| Прокси исчезает/банит | TMDB режет RU/BY сам; CUB-домены живут по своему усмотрению; `byskaz` уже мёртв | Координатор по образцу JacRed ([32-search-plan.md](../32-search-plan.md), раздел «Правила переключения»): параллельный старт следующего через 4 с, лимит 10 с на хост, пауза 5 минут после ошибки, `Retry-After` для 429; статус хоста — локально (DEVICE) |
| Rate limit на общий ключ | TMDB ~40 запросов/с на IP ([developer.themoviedb.org/docs/rate-limiting](https://developer.themoviedb.org/docs/rate-limiting)); ключ один на всех пользователей; операторы чужих прокси могут выжигать квоту | 429 уже обрабатывается (`CatalogError.RateLimited`); при 429 от зеркала — переключение на следующий хост, а не повтор |
| DNS-подмена провайдера | `api.themoviedb.org` резолвится в заглушку | Не наша зона (настройка пользователя: DoH/статические записи); при Unreachable — перебор хостов, это частично спасает |
| Блокировка Cloudflare-инфраструктуры в РФ | CF-зеркала Lampa «обычно недоступны вместе с основным адресом при фильтрации Cloudflare» ([lampa.help](https://lampa.help/posts/lampa-working-mirrors)) | `workers.dev`-прокси — не гарантированный путь из РФ; см. §7 |

**Рекомендуемый дизайн (предложение, требует решения владельца):**

1. Список API-хостов в приложении (обновляется с APK), образцы — §5; переключение по правилам JacRed.
2. Отдельные списки API и изображений: замер показал, что `apitmdb.*` не отдаёт `/t/p/` (404), а текущий `TmdbConfig.proxyUrl` связывает оба базовых адреса с одним хостом — нужна раздельная настройка (см. §8).
3. Проба хоста перед использованием: `/3/configuration` + проверка формы (`images.base_url`), как в gist DeMoN288; «зеркало-заглушка» (200 с HTML) не проходит.
4. Ключ не отправлять хостам без проверки прозрачности; при сомнении — форвард-прокси со сквозным TLS.
5. Health-чек и переключение — как A18 для поиска; UI-статус хоста («Сейчас», «не отвечает») — по образцу 8.21 дизайн-системы.

## 7. Самохостинг (кратко)

- **Cloudflare Worker** (образцы: [MakkaPakka518/tmdb-proxy](https://github.com/MakkaPakka518/tmdb-proxy) — транзит пути+query в `api.themoviedb.org`; [chervontsev/tmdb-proxy](https://github.com/chervontsev/tmdb-proxy)): бесплатный тариф — 100 000 запросов/сутки, платный — $5/мес. Ключ хранится в переменных окружения Worker, RU-пользователь его не видит; TMDB видит IP Cloudflare (не РФ) — гео-блокировка TMDB не срабатывает. **Риск:** домены `workers.dev`/CF-инфраструктура могут блокироваться RU-провайдерами — из РФ не проверено; lampa.help отмечает, что CF-зеркала обычно падают вместе с основным адресом при фильтрации CF.
- **Свой VPS-реверс-прокси** ([обсуждение r/selfhosted](https://reddit.com/r/selfhosted/comments/1l80wh9/proxy_tmdb_api_through_second_vps_best_approach)): VPS за границей, ~$3–5/мес; пользователь ходит на домен VPS; тот же риск блокировки домена, плюс свой TLS-сертификат.
- **Lampac TmdbProxy** ([документация](https://docs.lampac.dev/modules/tmdb-proxy)): кеш-прокси на сервере пользователя (порт 9118, Docker `ghcr.io/lampac-nextgen/lampac`); сервер ходит в TMDB со своего IP — в РФ-сети TMDB заблокирует и его; имеет смысл только на зарубежном VPS.
- **amodb.dev** — платная замена TMDB-совместимого API (см. §3.3); не зеркало, а другой провайдер; свой ключ, свои лимиты.

## 8. Что НЕ проверено

- **Работоспособность любого зеркала из российской сети** — все замеры 2026-12-19 сделаны вне РФ; это главный нерешённый вопрос, требуется прогон из РФ-сети (эмулятор/ТВ в РФ — не было).
- Принимает ли `apitmdb.*` наш ключ (проверялось только фиктивным; реальный ключ третьим хостам не отправлялся).
- Лимиты и баны операторов `apitmdb.*`, `numprx.307407.xyz`, `rootu.top` (данные операторов недоступны).
- Блокировка `workers.dev` и CF-инфраструктуры RU-провайдерами.
- `de.imagetmdb.com`, `apitmdb.durex.monster`, `rootu.top` — не отвечает с машины разработки; причина (DNS/TLS/фильтр) не уточнялась.
- Telegram-каналы RU-сообщества напрямую не открывались (требуют аккаунт/мессенджер); использованы веб-зеркала и форумы.
- GitHub code-search по заменам `api.themoviedb.org` (grep.app отдал 429) — выполнен только веб-поиск; полный перечень GitHub-репозиториев не собран.

## 9. Изменения вне объёма задачи (только перечень, правок не делал)

1. `TmdbConfig` ([TmdbCatalogProvider.kt](../../legacy/providers/catalog/tmdb/src/main/kotlin/app/plasmatv/providers/catalog/tmdb/TmdbCatalogProvider.kt), строки 53–61): `proxyUrl` связывает API и image-базы с одним хостом; нужно раздельное поле для изображения (или список хостов), т.к. `apitmdb.*` не отдаёт `/t/p/` (замер: 404).
2. Поддержка форвард-прокси (образец `numprx`) — отдельный механизм OkHttp `.proxy()`, не замена базового URL.
3. Координатор фолловера TMDB по образцу A18 ([32-search-plan.md](../32-search-plan.md)) — новая задача; решение о списке хостов — владелец ([11-decisions.md](../11-decisions.md)).
4. Обновить [дорожную карту](../10-roadmap.md) статусом новой задачи и записать решение владельца в [11-decisions.md](../11-decisions.md).