#!/usr/bin/env python3
"""Сверяет макеты с tokens.json: цвета, радиусы, минимальный кегль, контраст.

Запуск: python3 check.py; код выхода 1 при расхождении.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).parent
T = json.loads((ROOT / "tokens.json").read_text())
# Страницы, где ТВ нарисован в px: 2 px = 1 dp.
PX2 = {"tv-home.html"}
# Не наши цвета или рисунок: системный заголовок окна, градиенты знака, чёрное поле видео, тень меню, цвет страницы index.
EXTRA = {"#2B2B31", "#C9C9CF", "#00000080", "#9B5CFF", "#FF4D9D", "#FF2D4A", "#FFA03D", "#2F6BFF", "#45E0FF",
         "#12081F", "#1C0708", "#050F22", "#F4F3F859", "#F4F3F866", "#F4F3F899", "#5FD39A40", "#FF808040", "#F2C46D40", "#F2C46D66"}
errors: list[str] = []


def flat(color: str, under: str) -> str:
    if len(color) == 7:
        return color
    a = int(color[7:9], 16) / 255
    return "#" + "".join(f"{round(int(color[i:i+2], 16) * a + int(under[i:i+2], 16) * (1 - a)):02X}" for i in (1, 3, 5))


def lum(color: str) -> float:
    v = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    v = [x / 12.92 if x <= 0.03928 else ((x + 0.055) / 1.055) ** 2.4 for x in v]
    return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2]


def contrast(text: str, back: str, under: str = "#0A0A0F") -> float:
    back = flat(back, under)
    a, b = sorted((lum(flat(text, back)), lum(back)), reverse=True)
    return (a + 0.05) / (b + 0.05)


C = {k: v["value"] for k, v in T["color"].items()}
kit = (ROOT / "kit.css").read_text()
for name, tok in T["color"].items():
    if tok["css"] and f'{tok["css"]}:{tok["value"]}' not in kit:
        errors.append(f'kit.css: {tok["css"]} не равен токену {name} {tok["value"]}')
for name, th in T["theme"].items():
    if f'--ac:{th["accent"]};--on:{th["onAccent"]}' not in kit:
        errors.append(f"kit.css: тема {name} не совпадает с токенами")

known = {v.upper() for v in C.values()} | {v.upper() for v in T["avatar"].values()} | EXTRA
known |= {t[k].upper() for t in T["theme"].values() for k in ("accent", "onAccent")}
radii = set(T["radius"].values()) | {2, 3, 4}
for page in sorted(ROOT.iterdir()):
    if page.suffix not in {".css", ".html", ".js"} or page.name in {"index.html", "screens.js"}:
        continue
    text = page.read_text()
    for m in re.finditer(r"#[0-9A-Fa-f]{8}\b|#[0-9A-Fa-f]{6}\b", text):
        # #0A0A0F с любой прозрачностью — затемнения из раздела 2.4.
        if m[0].upper() not in known and not m[0].upper().startswith("#0A0A0F"):
            errors.append(f"{page.name}: цвет {m[0]} вне токенов")
    for m in re.finditer(r"([^{}]*)\{([^{}]*)\}", text):
        k = 2 if page.name in PX2 or (page.name == "title.html" and "data-ff=tv" in m[1]) else 1
        for r in re.findall(r"border-radius:(\d+)px", m[2]):
            if int(r) / k not in radii:
                errors.append(f"{page.name}: радиус {int(r) / k:g} dp у {m[1].strip()[-40:]}")
        for s in re.findall(r"font(?:-size)?:(?:\d00 )?([\d.]+)px", m[2]):
            if float(s) / k < T["font"]["minSize"]:
                errors.append(f"{page.name}: кегль {float(s) / k:g} у {m[1].strip()[-40:]}")

surfaces = ["bg", "surface1", "surface2", "surface3"]
pairs = [(t, s, C[t], C[s], "#0A0A0F") for t in ("textPrimary", "textSecondary", "ok", "warn", "error") for s in surfaces]
pairs += [("textTertiary", s, C["textTertiary"], C[s], "#0A0A0F") for s in surfaces[:3]]
pairs += [(t, "focusPlate", C[t], C["focusPlate"], "#0A0A0F") for t in ("textPrimary", "onPlateSecondary")]
pairs += [(t, "plateTag", C[t], C["plateTag"], C["focusPlate"]) for t in ("textPrimary", "ok", "warn", "error")]
pairs += [(a, b, C[a], C[b], "#0A0A0F") for a, b in (("ok", "okContainer"), ("warn", "warnContainer"), ("error", "errorContainer"),
          ("hdr", "hdrContainer"), ("onBrandBadge", "imdb"), ("onBrandBadge", "tmdb"), ("textPrimary", "onImageRaised"))]
for n, th in T["theme"].items():
    pairs += [(n, s, th["accent"], C[s], "#0A0A0F") for s in surfaces]
    pairs += [(f"{n}.onAccent", "accent", th["onAccent"], th["accent"], "#0A0A0F"), (n, "tint", th["accent"], th["tint"], "#0A0A0F"),
              (n, "plateTag", th["accent"], C["plateTag"], C["focusPlate"])]
low = 99.0
for a, b, text, back, under in pairs:
    value = contrast(text, back, under)
    low = min(low, value)
    if value < 4.5:
        errors.append(f"контраст {a} на {b}: {value:.2f}")

print("\n".join(errors) or f"Совпадает: {len(pairs)} пар контраста, минимум {low:.2f}")
sys.exit(bool(errors))
