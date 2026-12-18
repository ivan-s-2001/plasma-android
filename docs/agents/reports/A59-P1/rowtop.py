#!/usr/bin/env python3
"""A59-P1: смещение верха первой крупной плашки (строка раздачи / скелетон строки) между кадрами.

rowtop.py FRAMES_DIR X Y0 Y1 MINLEN NTH R,G,B [R,G,B ...]

В колонке x (px, 1920x1080) ищет в диапазоне Y0..Y1 NTH-й (1 — первый) непрерывный участок «плашки» (цвет из списка; скелетон 21,22,29,
строка раздачи 18,18,25) длиной не меньше MINLEN px и печатает y его верха по кадрам. Баннер короче MINLEN в счёт не идёт.
Итог: смещение = max(y) - min(y) по кадрам, где плашка найдена.
"""
import sys, glob
from PIL import Image

COLORS = []  # (r, g, b): цвета плашек; допуск 2 по каналу (баннер поиска отличается от скелетона на 6)

def is_plate(p):
    return any(all(abs(a - c) <= 2 for a, c in zip(p, color)) for color in COLORS)

def main():
    d = sys.argv[1]; x, y0, y1, minlen, nth = map(int, sys.argv[2:7])
    COLORS.extend(tuple(map(int, a.split(','))) for a in sys.argv[7:])
    tops = []
    for f in sorted(glob.glob(d + "/*.png")):
        im = Image.open(f).convert("RGB")
        run = 0; top = None; seen = 0; counted = False
        for y in range(y0, y1):
            if is_plate(im.getpixel((x, y))):
                run += 1
                if run == 1: start = y; counted = False
                if run >= minlen and not counted:
                    counted = True; seen += 1
                    if seen == nth: top = start; break
            else:
                run = 0
        tops.append(top)
    print(" ".join("%d:%s" % (i + 1, "нет" if t is None else t) for i, t in enumerate(tops)))
    found = [t for t in tops if t is not None]
    print("кадров %d, найдено в %d, смещение %d px (%d dp)" % (len(tops), len(found), max(found) - min(found), (max(found) - min(found)) // 2) if found else "ничего не найдено")

main()
