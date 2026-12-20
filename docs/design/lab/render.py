#!/usr/bin/env python3
"""Снимает PNG 1920×1080 всех сцен лабораторий и собирает сводные листы.

Запуск: python3 docs/design/lab/render.py [каталог вывода]
По умолчанию вывод — docs/reviews/DESIGN-SYSTEM-V2/. Нужны Pillow и firefox в PATH
(google-chrome на машине отсутствует; команда §9 с Chrome даёт тот же размер кадра).
"""
import os, subprocess, sys
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, '..', '..', 'reviews', 'DESIGN-SYSTEM-V2')
os.makedirs(OUT, exist_ok=True)

def shot(page, query, name):
    path = os.path.join(OUT, name)
    subprocess.run(['firefox', '--headless', '--screenshot', path, '--window-size=1920,1080',
                    'file://' + os.path.join(HERE, page) + '?' + query],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120)
    return path

focus = [shot('focus.html', 'v=%d' % i, 'focus-F%d.png' % i) for i in range(10)]
pal = [shot('palette.html', 'p=%d' % i, 'palette-P%d.png' % i) for i in range(4)]

def font(size):
    for p in ('/usr/share/fonts/TTF/DejaVuSans-Bold.ttf', '/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf'):
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()

def grid(paths, labels, out, cols=2, crop=None, scale=0.5):
    ims = []
    for p in paths:
        im = Image.open(p).convert('RGB')
        if crop:
            im = im.crop(crop)
        ims.append(im.resize((int(im.width * scale), int(im.height * scale)), Image.LANCZOS))
    w, h = ims[0].size
    rows = (len(ims) + cols - 1) // cols
    sheet = Image.new('RGB', (w * cols, h * rows), (0, 0, 0))
    d = ImageDraw.Draw(sheet)
    for k, (im, lab) in enumerate(zip(ims, labels)):
        x, y = (k % cols) * w, (k // cols) * h
        sheet.paste(im, (x, y))
        if lab:
            d.rectangle((x + 8, y + 8, x + 8 + 14 * len(lab) + 16, y + 40), fill=(0, 0, 0))
            d.text((x + 16, y + 12), lab, fill=(255, 255, 255), font=font(18))
    sheet.save(os.path.join(OUT, out))

L = ['F%d' % i for i in range(10)]
grid(focus[0:4], L[0:4], 'sheet-focus-1-F0-F3.png')
grid(focus[4:8], L[4:8], 'sheet-focus-2-F4-F7.png')
grid(focus[8:10], L[8:10], 'sheet-focus-3-F8-F9.png')
# все варианты: ряд постеров (x 92…1292, y 246…676) и тест на любом постере (y 736…1036), 2 столбца × 5 строк
grid(focus, L, 'sheet-focus-all-rows.png', cols=2, crop=(92, 246, 1292, 676), scale=0.8)
grid(focus, L, 'sheet-focus-all-strips.png', cols=2, crop=(92, 736, 1292, 1036), scale=0.8)
grid(pal, ['P%d' % i for i in range(4)], 'sheet-palette.png')
print('ok', OUT)
