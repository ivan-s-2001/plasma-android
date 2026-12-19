# Фикстура прототипов UI-рантаймов

Генератор фикстуры (CONTRACT §2): каталог, постеры, бэкдропы, видео и иконки;
HTTP-раздача `fixture/out/` на порту 8765 (`fixture/serve.py`).

## Режимы картинок (CONTRACT §2, требование владельца 2026-12-18)

- При заданной переменной окружения `PLASMA_LIVE_TMDB_KEY` (никогда не печатается,
  не логируется, не сохраняется) — реальные постеры TMDB `w342` и фоны `w1280`,
  русские заголовки/описания; троттлинг ≤20 запросов/с; кеш в `fixture/out/`
  (существующие файлы пропускаются).
- Без ключа — синтетические градиентные JPEG с шумом тех же размеров
  (постер 342×513, фон 1280×720, q85). Только для смоук-тестов, не для измерений;
  в REPORT.md режим помечается явно.
- Кеш данных: если `fixture/out/data.json` уже есть, список элементов переиспользуется,
  отсутствующие картинки догенерируются/догружаются.

## Запуск

```sh
cd experiments/ui-proto
python3 fixture/gen.py          # синтетика (без ключа) или TMDB (с PLASMA_LIVE_TMDB_KEY)
python3 fixture/serve.py        # порт 8765; --delay <мс> фиксирует задержку, 0 выключает
```

Предусловия: Python 3 с Pillow, `ffmpeg` в PATH. Выход — `fixture/out/` (в git не попадает;
перезапись каталога целиком, повторный запуск безопасен).

**Бандл веб-приложения в фикстуру НЕ копируется** (исправление 2026-12-19): `index.html`, JS, CSS
и шрифты живут в APK и грузятся через WebViewAssetLoader (домен `appassets.androidplatform.net`,
`setHttpAllowed(true)`, http-страница — иначе Chromium блокирует http-картинки как mixed content);
по HTTP из baseUrl идут только `data.json`, картинки и видео (CONTRACT §2). baseUrl передаётся
приложению через `am start --es baseUrl`, JS читает его из query-параметра страницы.

## serve.py (CONTRACT §2)

Только стандартная библиотека Python 3. `fixture/out/` на порту 8765 (эмулятор получает
`http://10.0.2.2:8765/`, ТВ — `http://<pc-lan-ip>:8765/`). Задержка на каждый запрос —
заменитель CDN: детерминированные 40–160 мс (seed 42), `--delay` переопределяет, `0` выключает.
Каждый ответ: `Cache-Control: max-age=3600`, `Access-Control-Allow-Origin: *` (страница бандла
живёт на `appassets.androidplatform.net`, фетчи к `10.0.2.2` — кросс-доменные, CORS обязателен).
Каждый запрос логируется с задержкой.

## Состав выхода

- `data.json` — 8 строк × 40 элементов = 320 элементов; каждый 7-й заголовок строки ≥45 символов;
  описания 300–400 символов; синтетический режим детерминирован (два запуска байт-идентичны).
- `posters/*.jpg` — 320 файлов 342×513, JPEG q85 (синтетика: градиент с шумом ≈58–60 КБ
  и название; TMDB: реальные постеры w342).
- `backdrops/*.jpg` — синтетика: 40 различных файлов 1280×720 (`b<N>.jpg` через `i % 40`);
  TMDB: реальные фоны w1280 по элементам.
- `icons/*.svg` — 6 иконок рельса + 5 иконок плеера (24×24, контурные пути); веб-рантайм
  рендерит те же пути как inline SVG.
- `video.mp4` — 1920×1080, 24000/1001 fps, H.264 High, 8 Mbps, 120 с (`testsrc2`),
  звук AAC стерео 48 кГц (`sine`); раздаётся по HTTP для Media3-стриминга.

## Самопроверка

```sh
python3 fixture/gen.py
cp fixture/out/data.json /tmp/data1.json
python3 fixture/gen.py
cmp /tmp/data1.json fixture/out/data.json   # байт-идентично (синтетика)
ls fixture/out/posters | wc -l             # 320
ls fixture/out/icons | wc -l               # 11
ffprobe -v error -show_entries format=duration -of csv=p=0 fixture/out/video.mp4  # 120.000000
python3 fixture/serve.py --delay 0 &       # проверка раздачи
curl -sI http://127.0.0.1:8765/data.json   # 200, Cache-Control
```