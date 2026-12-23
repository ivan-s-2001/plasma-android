#!/usr/bin/env python3
"""Рисует абстрактные заглушки вместо кадров, постеров и портретов в img/.

Набор имён берётся из файлов макетов, цвет и форма зависят только от имени файла.
Нужен Pillow: python3 placeholders.py
"""
import colorsys
import math
import random
import re
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).parent
OUT = ROOT / "img"
SIZES = {"wide": (960, 540), "poster": (300, 450), "face": (240, 360)}


def names() -> set[str]:
    text = "".join(p.read_text() for p in ROOT.iterdir() if p.suffix in {".js", ".html"})
    found = set(re.findall(r"(?<![-\w])([a-z0-9]+(?:-[a-z]\d*)?)\.webp", text))
    keys = re.findall(r"^([a-z0-9]+):\{\"title\"", text, re.M)
    # Имена вида ${k}-b1.webp собираются в разметке, поэтому берём все кадры и постер.
    return found | {f"{k}-{s}" for k in keys for s in ("p", "b0", "b1", "b2", "b3")}


def kind(name: str) -> str:
    if re.search(r"-(b|e)\d+$", name):
        return "wide"
    return "face" if re.search(r"-c\d+$", name) else "poster"


def rgb(h: float, s: float, v: float) -> tuple[int, int, int]:
    return tuple(round(c * 255) for c in colorsys.hsv_to_rgb(h % 1, s, v))


def draw(name: str) -> Image.Image:
    w, h = SIZES[kind(name)]
    # Кадры одного фильма держатся одной гаммы.
    hue = random.Random(name.split("-")[0]).random()
    rnd = random.Random(name)
    hue += rnd.uniform(-0.04, 0.04)
    top, low = rgb(hue + 0.06, 0.55, 0.30), rgb(hue, 0.62, 0.72)
    img = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(img)
    for y in range(h):
        t = (y / h) ** 1.3
        d.line([(0, y), (w, y)], fill=tuple(round(a + (b - a) * t) for a, b in zip(top, low)))
    if kind(name) == "face":
        skin = rgb(hue + 0.5, 0.18, 0.80)
        d.ellipse([w * 0.12, h * 0.68, w * 0.88, h * 1.4], fill=rgb(hue + 0.5, 0.40, 0.28))
        d.rectangle([w * 0.42, h * 0.55, w * 0.58, h * 0.74], fill=skin)
        d.ellipse([w * 0.30, h * 0.24, w * 0.70, h * 0.64], fill=skin)
        return img
    r = w * rnd.uniform(0.09, 0.16) * (1 if w > h else 1.7)
    cx, cy = w * rnd.uniform(0.45, 0.8), h * rnd.uniform(0.28, 0.48)
    glow = Image.new("L", (w, h))
    ImageDraw.Draw(glow).ellipse([cx - r * 1.7, cy - r * 1.7, cx + r * 1.7, cy + r * 1.7], fill=110)
    img.paste(rgb(hue + 0.03, 0.30, 1), mask=glow.filter(ImageFilter.GaussianBlur(r * 0.6)))
    d = ImageDraw.Draw(img)
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=rgb(hue + 0.05, 0.22, 0.97))
    for i in range(3):
        base, amp = h * (0.62 + i * 0.12), h * (0.09 - i * 0.02)
        a, b, k = rnd.uniform(0, 6), rnd.uniform(0, 6), rnd.uniform(1.2, 2.6)
        ridge = [
            (x, base + amp * (math.sin(x / w * 3.1 * k + a) + 0.4 * math.sin(x / w * 9 * k + b)))
            for x in range(0, w + 6, 6)
        ]
        d.polygon([(0, h), *ridge, (w, h)], fill=rgb(hue + 0.02 * i, 0.60, 0.42 - i * 0.13))
    return img


def main() -> None:
    OUT.mkdir(exist_ok=True)
    wanted = names()
    for old in OUT.glob("*.webp"):
        if old.stem not in wanted:
            old.unlink()
    for name in sorted(wanted):
        draw(name).save(OUT / f"{name}.webp", quality=72, method=6)
    print(f"{len(wanted)} файлов в {OUT.name}/")


if __name__ == "__main__":
    main()
