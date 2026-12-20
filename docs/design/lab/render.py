#!/usr/bin/env python3
"""Снимает PNG 1920×1080 всех сцен лабораторий и собирает сводные листы.

Запуск: python3 docs/design/lab/render.py [--f3|--v1] [каталог вывода]
--v1 — только итерация 1 (F0…F9, палитры), --f3 — только итерация 2 (F3a…F3d, префикс f3-),
--i3 — только итерация 3 (акцентные A1…A3, подпись T0…T3, карточки без подложки K0…K3; префиксы f3i-, f3i-card-); без флага — всё.
По умолчанию вывод — docs/reviews/DESIGN-SYSTEM-V2/. Нужны Pillow и firefox в PATH
(google-chrome на машине отсутствует; команда §9 с Chrome даёт тот же размер кадра).
"""
import os, subprocess, sys
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ARGS = [a for a in sys.argv[1:] if not a.startswith('--')]
FLAGS = [a for a in sys.argv[1:] if a.startswith('--')]
ONLY = [f for f in FLAGS if f in ('--v1', '--f3', '--i3')]
DO_V1 = not ONLY or '--v1' in ONLY
DO_F3 = not ONLY or '--f3' in ONLY
DO_I3 = not ONLY or '--i3' in ONLY
OUT = ARGS[0] if ARGS else os.path.join(HERE, '..', '..', 'reviews', 'DESIGN-SYSTEM-V2')
os.makedirs(OUT, exist_ok=True)

def shot(page, query, name):
    path = os.path.join(OUT, name)
    subprocess.run(['firefox', '--headless', '--screenshot', path, '--window-size=1920,1080',
                    'file://' + os.path.join(HERE, page) + '?' + query],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120)
    return path

if DO_V1:
    focus = [shot('focus.html', 'v=%d' % i, 'focus-F%d.png' % i) for i in range(10)]
    pal = [shot('palette.html', 'p=%d' % i, 'palette-P%d.png' % i) for i in range(4)]

def font(size):
    for p in ('/usr/share/fonts/TTF/DejaVuSans-Bold.ttf', '/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf'):
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()

def grid(paths, labels, out, cols=2, crop=None, scale=0.5, right=False):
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
            lx = x + w - 14 * len(lab) - 24 if right else x
            d.rectangle((lx + 8, y + 8, lx + 8 + 14 * len(lab) + 16, y + 40), fill=(0, 0, 0))
            d.text((lx + 16, y + 12), lab, fill=(255, 255, 255), font=font(18))
    sheet.save(os.path.join(OUT, out))

if DO_V1:
    L = ['F%d' % i for i in range(10)]
    grid(focus[0:4], L[0:4], 'sheet-focus-1-F0-F3.png')
    grid(focus[4:8], L[4:8], 'sheet-focus-2-F4-F7.png')
    grid(focus[8:10], L[8:10], 'sheet-focus-3-F8-F9.png')
    # все варианты: ряд постеров (x 92…1292, y 246…676) и тест на любом постере (y 736…1036), 2 столбца × 5 строк
    grid(focus, L, 'sheet-focus-all-rows.png', cols=2, crop=(92, 246, 1292, 676), scale=0.8)
    grid(focus, L, 'sheet-focus-all-strips.png', cols=2, crop=(92, 736, 1292, 1036), scale=0.8)
    grid(pal, ['P%d' % i for i in range(4)], 'sheet-palette.png')

if DO_F3:
    SC = ['1-row', '2-continue', '3-grid', '4-crop']
    V = 'abcd'
    f3 = {}
    for k in V:
        for i, nm in enumerate(SC, 1):
            f3[(k, i)] = shot('focus.html', 'f3=%s&s=%d' % (k, i), 'f3-F3%s-%s.png' % (k, nm))
    comp = [shot('focus.html', 'f3=comp&s=%d' % i, 'f3-comp-%d.png' % i) for i in (1, 2)]
    LB = ['F3' + k for k in V]
    for i, nm in enumerate(SC, 1):
        paths = [f3[(k, i)] for k in V]
        grid(paths, LB, 'f3-sheet-%s.png' % nm, cols=2, right=True)
    # ряд главной крупнее: только область ряда сцены 1 (x 48…1376, y 232…708), 1 столбец → читается подпись
    grid([f3[(k, 1)] for k in V], LB, 'f3-sheet-rows.png', cols=2, crop=(48, 232, 1380, 706), scale=0.75, right=True)
    grid([f3[(k, 3)] for k in V], LB, 'f3-sheet-grids.png', cols=2, crop=(48, 232, 1700, 880), scale=0.5, right=True)
    grid(comp, ['компоненты 1', 'компоненты 2'], 'f3-sheet-components.png', cols=1, scale=0.75)
if DO_I3:
    A = {k: shot('focus.html', 'i3=%d' % k, 'f3i-A%d.png' % k) for k in (1, 2, 3)}
    cmpp = shot('focus.html', 'i3=cmp', 'f3i-compare.png')
    txt = shot('focus.html', 'i3=t', 'f3i-text.png')
    PN = ['1-row', '2-grid', '3-continue']
    K = {}
    for k in range(4):
        for i, nm in enumerate(PN, 1):
            K[(k, i)] = shot('focus.html', 'i3k=%d&s=%d' % (k, i), 'f3i-card-K%d-%s.png' % (k, nm))
    grid([A[1], A[2], A[3], cmpp], ['A1', 'A2', 'A3', 'сравнение'], 'f3i-sheet-accent.png', cols=2, right=True)
    LK = ['K%d' % k for k in range(4)]
    for i, nm in enumerate(PN, 1):
        grid([K[(k, i)] for k in range(4)], LK, 'f3i-card-sheet-%s.png' % nm, cols=2, right=True)
print('ok', OUT)
