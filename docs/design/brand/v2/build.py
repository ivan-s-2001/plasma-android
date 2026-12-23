#!/usr/bin/env python3
"""Собирает бренд-набор Plasma 2.0: SVG, PNG и ресурсы Android из одной геометрии.

Запуск: python3 docs/design/brand/v2/build.py [путь к chrome-headless-shell]
Без аргумента собираются только SVG и XML; PNG требуют Chromium.
"""
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
# (низ градиента, верх градиента, фон, акцент интерфейса)
THEMES = {
    "argon": ("#9B5CFF", "#FF4D9D", "#12081F", "#C7B6F7"),
    "neon": ("#FF2D4A", "#FFA03D", "#1C0708", "#FF9A6B"),
    "xenon": ("#2F6BFF", "#45E0FF", "#050F22", "#A8D0F5"),
}
DEFAULT = "argon"
# Знак: клетка 100×100, габарит x 20…80, y 14…86; треугольник вырезан (evenodd)
P = ("M28.5,14 H54 A26,26 0 0 1 54,66 H37 V77.5 A8.5,8.5 0 0 1 20,77.5 V22.5 A8.5,8.5 0 0 1 28.5,14 Z "
     "M48.76,27.341 L66.76,37.841 A2.5,2.5 0 0 1 66.76,42.159 L48.76,52.659 "
     "A2.5,2.5 0 0 1 45,50.5 V29.5 A2.5,2.5 0 0 1 48.76,27.341 Z")
# Буквы LASMA: осевые линии, толщина 17 с круглыми концами — как ножка знака
LETTERS = [
    "M96.5,22.5 V77.5 H127.5",
    "M149,77.5 V45.5 A22,22 0 0 1 193,45.5 V77.5 M149,58 H193",
    "M255.5,31 C251.5,25 244.5,22.5 236.5,22.5 C225.5,22.5 217.5,27.5 217.5,36 C217.5,45 226.5,47.5 237,50 "
    "C247.5,52.5 256.5,55 256.5,64 C256.5,72.5 248.5,77.5 237,77.5 C228.5,77.5 220.5,74.5 216.5,68",
    "M280,77.5 V38 A15.5,15.5 0 0 1 311,38 V77.5 M311,38 A15.5,15.5 0 0 1 342,38 V77.5",
    "M365.5,77.5 V45.5 A22,22 0 0 1 409.5,45.5 V77.5 M365.5,58 H409.5",
]
WHITE, INK = "#F4F3F8", "#12081F"


def grad(theme):
    a, b = THEMES[theme][:2]
    return (f'<linearGradient id="g" x1="20" y1="86" x2="80" y2="13" gradientUnits="userSpaceOnUse">'
            f'<stop stop-color="{a}"/><stop offset="1" stop-color="{b}"/></linearGradient>')


def glow(theme, where='cx="0.79" cy="0.15" r="0.75"'):
    a = THEMES[theme][0]
    return (f'<radialGradient id="r" {where}><stop stop-color="{a}" stop-opacity="0.5"/>'
            f'<stop offset="1" stop-color="{a}" stop-opacity="0"/></radialGradient>')


def mark(fill):
    return f'<path fill="{fill}" fill-rule="evenodd" d="{P}"/>'


def word(color):
    return (f'<path fill="none" stroke="{color}" stroke-width="17" stroke-linecap="round" '
            f'stroke-linejoin="round" d="{" ".join(LETTERS)}"/>')


def svg(box, body, defs="", size=None):
    w, h = size or box.split()[2:]
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="{box}">'
            f'{f"<defs>{defs}</defs>" if defs else ""}{body}</svg>\n')


def write(path, text):
    path = os.path.join(HERE, path)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write(text)


def banner(theme):
    s = 2.55  # ширина слова 398 ед. → 1015 px из 1280
    body = (f'<rect width="1280" height="720" fill="{THEMES[theme][2]}"/><rect width="1280" height="720" fill="url(#r)"/>'
            f'<g transform="translate({(1280 - 398 * s) / 2:.1f} 360) scale({s}) translate(-20 -50)">'
            f'{mark("url(#g)")}{word("#FFFFFF")}</g>')
    return svg("0 0 1280 720", body, grad(theme) + glow(theme, 'cx="1010" cy="110" r="900" gradientUnits="userSpaceOnUse"'))


def icon(theme):
    body = (f'<rect width="100" height="100" fill="{THEMES[theme][2]}"/><rect width="100" height="100" fill="url(#r)"/>'
            f'<g transform="translate(50 50) scale(0.72) translate(-50 -50)">{mark("url(#g)")}</g>')
    return svg("0 0 100 100", body, grad(theme) + glow(theme), (512, 512))


def vector(fill):
    # Слой адаптивной иконки 108×108: масштаб 0.66 держит знак внутри безопасного круга 66 dp
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            '    <group android:translateX="21" android:translateY="21" android:scaleX="0.66" android:scaleY="0.66">\n'
            f'        <path android:fillType="evenOdd" android:pathData="{P}"{fill}\n'
            '    </group>\n</vector>\n')


def main():
    for t in THEMES:
        write(f"svg/plasma-mark-{t}.svg", svg("0 0 100 100", mark("url(#g)"), grad(t)))
        write(f"svg/plasma-logo-{t}.svg", svg("20 13 398 74", mark("url(#g)") + word(WHITE), grad(t)))
        write(f"svg/tv-banner-{t}.svg", banner(t))
        write(f"svg/icon-{t}.svg", icon(t))
    for name, c in (("white", WHITE), ("ink", INK)):
        write(f"svg/plasma-mark-{name}.svg", svg("0 0 100 100", mark(c)))
        write(f"svg/plasma-logo-{name}.svg", svg("20 13 398 74", mark(c) + word(c)))
    a, b, bg, _ = THEMES[DEFAULT]
    gradient = ('>\n            <aapt:attr name="android:fillColor">\n'
                '                <gradient android:type="linear" android:startX="20" android:startY="86"\n'
                f'                    android:endX="80" android:endY="13" android:startColor="{a}" android:endColor="{b}" />\n'
                '            </aapt:attr>\n        </path>')
    write("android/drawable/ic_launcher_foreground.xml", vector(gradient))
    write("android/drawable/ic_launcher_monochrome.xml", vector(' android:fillColor="#FFFFFF" />'))
    write("android/drawable/ic_launcher_background.xml",
          '<?xml version="1.0" encoding="utf-8"?>\n<layer-list xmlns:android="http://schemas.android.com/apk/res/android">\n'
          f'    <item><shape><solid android:color="{bg}" /></shape></item>\n'
          f'    <item><shape><gradient android:type="radial" android:centerX="0.79" android:centerY="0.15"\n'
          f'        android:gradientRadius="75%p" android:startColor="#80{a[1:]}" android:endColor="#00{a[1:]}" /></shape></item>\n'
          '</layer-list>\n')
    if len(sys.argv) < 2:
        return
    jobs = [(f"tv-banner-{t}", 1280, 720, 1, f"png/tv-banner-{t}-1280x720.png") for t in THEMES]
    jobs += [(f"icon-{t}", 512, 512, 1, f"png/icon-{t}-512.png") for t in THEMES]
    jobs += [(f"tv-banner-{DEFAULT}", 640, 360, 0.5, "android/drawable-xhdpi/tv_banner.png")]
    for name, w, h, k, out in jobs:
        out = os.path.join(HERE, out)
        os.makedirs(os.path.dirname(out), exist_ok=True)
        with tempfile.NamedTemporaryFile("w", suffix=".html") as page:
            page.write(f'<style>body{{margin:0}}img{{width:{w}px;height:{h}px;display:block}}</style>'
                       f'<img src="file://{HERE}/svg/{name}.svg">')
            page.flush()
            subprocess.run([sys.argv[1], "--no-sandbox", "--hide-scrollbars", "--allow-file-access-from-files",
                            f"--window-size={w},{h}", f"--screenshot={out}", f"file://{page.name}"],
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


if __name__ == "__main__":
    main()
