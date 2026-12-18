#!/usr/bin/env python3
"""A59-P1: смещение верха сетки постеров между кадрами.

gridtop.py FRAMES_DIR X1,X2,X3 Y0 Y1 [--from A --to B]

В каждой из колонок (px) ищет в Y0..Y1 первую точку, где 8 px подряд заметно светлее фона (хоть один канал > 36);
верх сетки = минимум по колонкам. Печатает по кадрам и итог: смещение = max - min по кадрам, где найдено.
"""
import sys, glob
from PIL import Image

def main():
    d = sys.argv[1]; xs = list(map(int, sys.argv[2].split(","))); y0, y1 = int(sys.argv[3]), int(sys.argv[4])
    files = sorted(glob.glob(d + "/*.png"))
    if "--from" in sys.argv or "--to" in sys.argv:
        a = int(sys.argv[sys.argv.index("--from") + 1]) if "--from" in sys.argv else 1
        b = int(sys.argv[sys.argv.index("--to") + 1]) if "--to" in sys.argv else len(files)
        files = files[a - 1:b]
    tops = []
    for f in files:
        im = Image.open(f).convert("RGB"); best = None
        for x in xs:
            run = 0
            for y in range(y0, y1):
                if max(im.getpixel((x, y))) > 36:
                    run += 1
                    if run == 8:
                        best = y - 7 if best is None else min(best, y - 7); break
                else: run = 0
        tops.append(best)
    print(" ".join("%d:%s" % (i + 1, "нет" if t is None else t) for i, t in enumerate(tops)))
    found = [t for t in tops if t is not None]
    print("кадров %d, найдено в %d, смещение %d px (%d dp)" % (len(tops), len(found), max(found) - min(found), (max(found) - min(found)) // 2) if found else "ничего не найдено")

main()
