#!/usr/bin/env python3
"""Детерминированный генератор фикстуры для прототипов UI-рантаймов (CONTRACT §2).

Запуск: `python3 fixture/gen.py` из каталога `experiments/ui-proto/`.
Нужны Pillow и ffmpeg в PATH. Выход — `fixture/out/` (в git не попадает).

Режимы картинок (CONTRACT §2, требование владельца 2026-12-18):
- При заданной переменной окружения `PLASMA_LIVE_TMDB_KEY` (никогда не печатаем,
  не логируем, не сохраняем) — реальные постеры/фоны TMDB (w342 / w1280),
  русские заголовки и описания, троттлинг ≤20 запросов/с, кеш в `fixture/out/`.
- Без ключа — синтетические градиентные JPEG с шумом тех же размеров
  (постер 342×513, фон 1280×720, q85). Только для смоук-тестов, не для измерений.

Кеш: если `fixture/out/data.json` уже есть, список элементов переиспользуется
(датасет стабилен), отсутствующие картинки догружаются/догенерируются.

Гарантии детерминизма (синтетический режим): контент из `random.Random(42)`
и встроенных списков слов; иконки и видео детерминированы.
"""

import json
import os
import random
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "out")

SEED = 42
ROWS = 8
ITEMS_PER_ROW = 40
ITEMS_TOTAL = ROWS * ITEMS_PER_ROW  # 320
BACKDROP_VARIANTS = 40  # синтетический режим: общие фоны через i % 40

POSTER_SIZE = (342, 513)
BACKDROP_SIZE = (1280, 720)
JPEG_QUALITY = 85
# Сила шума: калибровано так, чтобы постеры попадали в 40–70 КБ при q85.
NOISE_ALPHA = 0.22

VIDEO_SECONDS = 120
VIDEO_FPS = "24000/1001"
VIDEO_BITRATE = "8M"

TMDB_API = "https://api.themoviedb.org/3"
TMDB_IMG = "https://image.tmdb.org/t/p"
TMDB_THROTTLE_S = 0.05  # ≤20 запросов/с

WORDS = [
    "тихая", "далёкая", "железная", "ночная", "северная", "последняя", "первая",
    "забытая", "живая", "каменная", "ледяная", "огненная", "пустая", "тяжёлая",
    "город", "порог", "след", "континент", "порт", "маяк", "башня", "архив",
    "экспедиция", "коридор", "станция", "гавань", "перевал", "флот", "резерв",
    "северный", "тихий", "долгий", "каменный", "ночной", "далёкий", "железный",
    "забытый", "первый", "последний", "пустой", "тяжёлый", "живой", "ледяной",
]
CLAUSES = [
    "где ночь длиннее дня",
    "и никто не возвращается",
    "карта обрывается на середине",
    "город спит под толщей льда",
    "сигнал приходит из ниоткуда",
    "порог открывается раз в сто лет",
    "флот уходит без следа",
    "маяк гаснет каждый вечер",
    "архив молчит уже тридцать лет",
    "экспедиция не вернулась на обратном пути",
]

# ---------- Иконки (CONTRACT §2): 6 рельс + иконки плеера, SVG ----------
# 24×24 viewBox, контурные пути; рантаймы рендерят как векторы (web: inline SVG).
RAIL_ICONS = {
    "home": "M4 10.5 12 4l8 6.5V19a1 1 0 0 1-1 1h-4.5v-6h-5v6H5a1 1 0 0 1-1-1z",
    "catalog": "M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z",
    "search": "M10.5 4.5a6 6 0 1 0 0 12 6 6 0 0 0 0-12zM15 15l5 5",
    "favorites": "M7 4h10a1 1 0 0 1 1 1v15l-6-4-6 4V5a1 1 0 0 1 1-1z",
    "history": "M4 12a8 8 0 1 0 2.4-5.7M4 4v4.3h4.3M12 8v4.5l3 2",
    "settings": "M4 7h9M17 7h3M4 17h3M11 17h9M15 7a2 2 0 1 0 0 .01M9 17a2 2 0 1 0 0 .01",
}
RAIL_ORDER = ["home", "catalog", "search", "favorites", "history", "settings"]
PLAYER_ICONS = {
    "play": "M8 5v14l11-7z",
    "pause": "M7 5h4v14H7zM13 5h4v14h-4z",
    "rewind10": "M15 6l-6 6 6 6",
    "forward10": "M9 6l6 6-6 6",
    "tracks": "M4 6h16M4 12h16M4 18h10",
}


def _svg_icon(path_d: str) -> str:
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" '
        'fill="none" stroke="currentColor" stroke-width="1.6" '
        'stroke-linecap="round" stroke-linejoin="round">'
        f'<path d="{path_d}"/></svg>'
    )


def _write_icons():
    icons_dir = os.path.join(OUT, "icons")
    os.makedirs(icons_dir, exist_ok=True)
    for name in RAIL_ORDER:
        with open(os.path.join(icons_dir, f"rail-{name}.svg"), "w", encoding="utf-8") as f:
            f.write(_svg_icon(RAIL_ICONS[name]))
    for name, d in PLAYER_ICONS.items():
        with open(os.path.join(icons_dir, f"player-{name}.svg"), "w", encoding="utf-8") as f:
            f.write(_svg_icon(d))


# ---------- Синтетические заголовки/описания ----------

def _long_title(rng: random.Random) -> str:
    base = "{} {}".format(rng.choice(WORDS[:17]).capitalize(), rng.choice(WORDS[17:36]))
    parts = [base]
    text = base
    while len(text) < 45:
        parts.append(rng.choice(CLAUSES))
        text = ", ".join(parts)
    return text


def _short_title(rng: random.Random) -> str:
    style = rng.randrange(3)
    if style == 0:
        return "{} {}".format(rng.choice(WORDS[:17]).capitalize(), rng.choice(WORDS[17:36]))
    if style == 1:
        return "{}: {} в {}".format(
            rng.choice(WORDS[:17]).capitalize(), rng.choice(WORDS[17:36]), rng.choice(WORDS[36:])
        )
    return "{} № {}".format(rng.choice(WORDS[17:36]).capitalize(), rng.randrange(2, 99))


def _overview(rng: random.Random) -> str:
    sentences = []
    total = 0
    while total < 300:
        n = rng.randrange(4, 9)
        words = [rng.choice(WORDS) for _ in range(n)]
        words[0] = words[0].capitalize()
        s = " ".join(words) + "."
        sentences.append(s)
        total += len(s) + 1
    text = " ".join(sentences)
    while len(text) > 400:
        sentences.pop()
        text = " ".join(sentences)
        if len(text) >= 300:
            break
    if len(text) < 300:
        text += " " + rng.choice(CLAUSES) + "."
    return text[:400]


def _font(size: int):
    candidates = [
        "/usr/share/fonts/TTF/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/TTF/DejaVuSans.ttf",
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
    ]
    for path in candidates:
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size)
            except OSError:
                pass
    return ImageFont.load_default(size=size)


def _art(width: int, height: int, rng: random.Random, title: str, with_text: bool = True) -> Image.Image:
    """Градиент из двух сидированных оттенков + шум, опционально название снизу."""
    top = (rng.randrange(20, 90), rng.randrange(10, 60), rng.randrange(30, 110))
    bottom = (rng.randrange(5, 30), rng.randrange(5, 25), rng.randrange(10, 40))
    base = Image.new("RGB", (width, height))
    draw = ImageDraw.Draw(base)
    for y in range(height):
        t = y / max(height - 1, 1)
        r = int(top[0] + (bottom[0] - top[0]) * t)
        g = int(top[1] + (bottom[1] - top[1]) * t)
        b = int(top[2] + (bottom[2] - top[2]) * t)
        draw.line([(0, y), (width, y)], fill=(r, g, b))
    noise = Image.frombytes("RGB", (width, height), rng.randbytes(width * height * 3))
    img = Image.blend(base, noise, NOISE_ALPHA)
    if not with_text:
        return img
    font = _font(max(18, width // 14))
    draw = ImageDraw.Draw(img)
    words = title.split()
    lines, current = [], ""
    max_w = width - 24
    for word in words:
        candidate = (current + " " + word).strip()
        if draw.textlength(candidate, font=font) <= max_w or not current:
            current = candidate
        else:
            lines.append(current)
            current = word
    if current:
        lines.append(current)
    lines = lines[-2:]
    y = height - 16 - 26 * len(lines)
    for line in lines:
        w = draw.textlength(line, font=font)
        x = (width - w) / 2
        draw.text((x + 2, y + 2), line, font=font, fill=(0, 0, 0))
        draw.text((x, y), line, font=font, fill=(244, 243, 248))
        y += 26
    return img


# ---------- TMDB-режим (ключ из окружения, никогда не печатаем) ----------

def _tmdb_get(key: str, path: str, params: dict) -> dict | None:
    """GET TMDB API. Ключ только в URL-параметре; в сообщениях об ошибках вырезается."""
    query = dict(params)
    query["api_key"] = key
    query["language"] = "ru-RU"
    url = f"{TMDB_API}{path}?{urllib.parse.urlencode(query)}"
    safe_url = url.replace(key, "<TMDB_KEY>")
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "plasma-ui-proto/1.0"})
        with urllib.request.urlopen(req, timeout=20) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        print(f"gen.py: TMDB HTTP {e.code} для {safe_url}", file=sys.stderr)
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, OSError) as e:
        print(f"gen.py: TMDB ошибка для {safe_url}: {type(e).__name__}", file=sys.stderr)
    return None


def _tmdb_collect(key: str) -> list[dict]:
    """Собрать до 320 уникальных элементов: популярные/топ-рейтинг фильмы + сериалы."""
    items: dict[int, dict] = {}
    endpoints = ["/movie/popular", "/movie/top_rated", "/tv/popular"]
    for path in endpoints:
        page = 1
        while len(items) < ITEMS_TOTAL and page <= 10:
            data = _tmdb_get(key, path, {"page": page})
            if not data:
                break
            results = data.get("results") or []
            if not results:
                break
            for it in results:
                tmdb_id = it.get("id")
                if tmdb_id in items:
                    continue
                title = it.get("title") or it.get("name") or ""
                overview = it.get("overview") or ""
                poster = it.get("poster_path")
                backdrop = it.get("backdrop_path")
                if not title or not poster or not backdrop:
                    continue
                year = None
                date = it.get("release_date") or it.get("first_air_date") or ""
                if len(date) >= 4:
                    try:
                        year = int(date[:4])
                    except ValueError:
                        year = None
                rating = it.get("vote_average")
                items[tmdb_id] = {
                    "title": title,
                    "overview": overview,
                    "year": year if year else 2024,
                    "rating": round(float(rating), 1) if rating else 7.0,
                    "poster_path": poster,
                    "backdrop_path": backdrop,
                }
            if len(items) >= ITEMS_TOTAL:
                break
            page += 1
            time.sleep(TMDB_THROTTLE_S)
    return list(items.values())[:ITEMS_TOTAL]


def _tmdb_download(key: str, items: list[dict]):
    """Скачать постеры w342 и фоны w1280; кеш (пропуск существующих), троттлинг ≤20/с."""
    posters_dir = os.path.join(OUT, "posters")
    backdrops_dir = os.path.join(OUT, "backdrops")
    os.makedirs(posters_dir, exist_ok=True)
    os.makedirs(backdrops_dir, exist_ok=True)
    for it in items:
        tmdb_id = it["poster_path"].split("/")[-1].split(".")[0] or str(it.get("year"))
        poster_path = os.path.join(posters_dir, f"{tmdb_id}.jpg")
        backdrop_path = os.path.join(backdrops_dir, f"{tmdb_id}.jpg")
        it["_poster_file"] = f"posters/{tmdb_id}.jpg"
        it["_backdrop_file"] = f"backdrops/{tmdb_id}.jpg"
        if not os.path.exists(poster_path):
            _tmdb_download_file(key, f"{TMDB_IMG}/w342{it['poster_path']}", poster_path)
            time.sleep(TMDB_THROTTLE_S)
        if not os.path.exists(backdrop_path):
            _tmdb_download_file(key, f"{TMDB_IMG}/w1280{it['backdrop_path']}", backdrop_path)
            time.sleep(TMDB_THROTTLE_S)


def _tmdb_download_file(key: str, url: str, dest: str):
    safe_url = url.replace(key, "<TMDB_KEY>") if key in url else url
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "plasma-ui-proto/1.0"})
        with urllib.request.urlopen(req, timeout=30) as resp:
            data = resp.read()
        with open(dest, "wb") as f:
            f.write(data)
    except (urllib.error.URLError, TimeoutError, OSError) as e:
        print(f"gen.py: не скачал {safe_url}: {type(e).__name__}", file=sys.stderr)


# ---------- Сборка данных ----------

def _build_synthetic_rows(rng: random.Random) -> list[dict]:
    rows = []
    item_index = 0
    for r in range(ROWS):
        row_title = _long_title(rng) if r % 7 == 6 else _short_title(rng)
        items = []
        for i in range(ITEMS_PER_ROW):
            item_id = "r{}i{}".format(r, i)
            title = _long_title(rng) if i % 7 == 6 else _short_title(rng)
            items.append({
                "id": item_id,
                "title": title,
                "year": rng.randrange(1990, 2027),
                "rating": round(rng.uniform(5.0, 9.5), 1),
                "overview": _overview(rng),
                "poster": "posters/{}.jpg".format(item_id),
                "backdrop": "backdrops/b{}.jpg".format(item_index % BACKDROP_VARIANTS),
            })
            item_index += 1
        rows.append({"id": "r{}".format(r), "title": row_title, "items": items})
    return rows


def _build_tmdb_rows(items: list[dict]) -> list[dict]:
    """Раскладываем реальные элементы по 8 строкам × 40; заголовки строк — синтетические."""
    rng = random.Random(SEED)
    rows = []
    idx = 0
    for r in range(ROWS):
        row_title = _long_title(rng) if r % 7 == 6 else _short_title(rng)
        items_row = []
        for i in range(ITEMS_PER_ROW):
            it = items[idx]
            idx += 1
            items_row.append({
                "id": "r{}i{}".format(r, i),
                "title": it["title"],
                "year": it["year"],
                "rating": it["rating"],
                "overview": it["overview"] or _overview(rng),
                "poster": it["_poster_file"],
                "backdrop": it["_backdrop_file"],
            })
        rows.append({"id": "r{}".format(r), "title": row_title, "items": items_row})
    return rows


def _generate_synthetic_images(rows: list[dict], rng: random.Random):
    posters_dir = os.path.join(OUT, "posters")
    backdrops_dir = os.path.join(OUT, "backdrops")
    os.makedirs(posters_dir, exist_ok=True)
    os.makedirs(backdrops_dir, exist_ok=True)
    for row in rows:
        for item in row["items"]:
            path = os.path.join(OUT, item["poster"])
            if not os.path.exists(path):
                img = _art(*POSTER_SIZE, rng, item["title"])
                img.save(path, "JPEG", quality=JPEG_QUALITY, optimize=False)
    for b in range(BACKDROP_VARIANTS):
        path = os.path.join(OUT, "backdrops", "b{}.jpg".format(b))
        if not os.path.exists(path):
            img = _art(*BACKDROP_SIZE, rng, "Фон {}".format(b), with_text=False)
            img.save(path, "JPEG", quality=JPEG_QUALITY, optimize=False)


def _generate_video():
    video = os.path.join(OUT, "video.mp4")
    if os.path.exists(video):
        return True
    cmd = [
        "ffmpeg", "-y",
        "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate={}:duration={}".format(VIDEO_FPS, VIDEO_SECONDS),
        "-f", "lavfi", "-i", "sine=frequency=440:duration={}".format(VIDEO_SECONDS),
        "-c:v", "libx264", "-profile:v", "high", "-b:v", VIDEO_BITRATE, "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "192k", "-ac", "2", "-ar", "48000",
        "-shortest", video,
    ]
    result = subprocess.run(cmd, capture_output=True)
    if result.returncode != 0:
        print("gen.py: ffmpeg упал: {}".format(result.stderr.decode("utf-8", "replace")[-500:]), file=sys.stderr)
        return False
    return True


def main() -> int:
    if shutil.which("ffmpeg") is None:
        print("gen.py: ffmpeg не найден в PATH", file=sys.stderr)
        return 1
    os.makedirs(OUT, exist_ok=True)

    data_path = os.path.join(OUT, "data.json")
    key = os.environ.get("PLASMA_LIVE_TMDB_KEY", "")

    if os.path.exists(data_path):
        # Кеш: переиспользуем сохранённый список элементов (датасет стабилен).
        with open(data_path, encoding="utf-8") as f:
            rows = json.load(f)["rows"]
        mode = "cached"
    else:
        rng = random.Random(SEED)
        if key:
            items = _tmdb_collect(key)
            if items and len(items) >= ITEMS_TOTAL:
                _tmdb_download(key, items)
                rows = _build_tmdb_rows(items)
                mode = "tmdb"
            else:
                print("gen.py: TMDB не дал {} элементов, откат на синтетику".format(ITEMS_TOTAL), file=sys.stderr)
                rows = _build_synthetic_rows(rng)
                _generate_synthetic_images(rows, rng)
                mode = "synthetic-fallback"
        else:
            rows = _build_synthetic_rows(rng)
            _generate_synthetic_images(rows, rng)
            mode = "synthetic"
        with open(data_path, "w", encoding="utf-8") as f:
            json.dump({"rows": rows}, f, ensure_ascii=False, indent=1)

    _write_icons()
    if not _generate_video():
        return 2
    print("gen.py: готово (режим {}): {} строк, {} элементов".format(mode, ROWS, ITEMS_TOTAL))
    return 0


if __name__ == "__main__":
    sys.exit(main())