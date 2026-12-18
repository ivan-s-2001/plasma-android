#!/usr/bin/env python3
"""A59-P1: смещение раскладки между кадрами.

shift.py FRAMES_DIR X Y W H [--ref N] [--from A --to B]  (кадры A..B включительно)

Берёт шаблон (прямоугольник X,Y,W,H в px, 1920x1080) из опорного кадра (по умолчанию последний) и для каждого кадра
находит по вертикали (x фиксирован) положение с минимальной средней разницей. Печатает y по кадрам и итог:
смещение = max(y) - min(y) по кадрам, где шаблон найден (разница < порога); «нет» — блока в кадре нет.
Кадры: ffmpeg -i rec.mp4 -vf fps=15 FRAMES_DIR/%04d.png
"""
import sys, glob
import numpy as np
from PIL import Image

THRESH = 6.0  # средняя абсолютная разница по каналам, 0..255

def load(p):
    return np.asarray(Image.open(p).convert("L"), dtype=np.int16)

def main():
    d, x, y, w, h = sys.argv[1], *map(int, sys.argv[2:6])
    files = sorted(glob.glob(d + "/*.png"))
    if "--from" in sys.argv or "--to" in sys.argv:
        a = int(sys.argv[sys.argv.index("--from") + 1]) if "--from" in sys.argv else 1
        b = int(sys.argv[sys.argv.index("--to") + 1]) if "--to" in sys.argv else len(files)
        files = files[a - 1:b]
    ref = len(files) - 1
    if "--ref" in sys.argv:
        ref = int(sys.argv[sys.argv.index("--ref") + 1]) - 1
    tpl = load(files[ref])[y:y + h, x:x + w]
    ys = []
    for i, f in enumerate(files):
        img = load(f)[:, x:x + w]
        best, best_y = 1e9, None
        for yy in range(0, img.shape[0] - h + 1, 2):
            diff = np.abs(img[yy:yy + h] - tpl).mean()
            if diff < best:
                best, best_y = diff, yy
        # уточнение до 1 px
        if best_y is not None:
            for yy in range(max(0, best_y - 1), min(img.shape[0] - h, best_y + 1) + 1):
                diff = np.abs(img[yy:yy + h] - tpl).mean()
                if diff < best:
                    best, best_y = diff, yy
        ys.append(best_y if best < THRESH else None)
    line = " ".join("%d:%s" % (i + 1, "нет" if v is None else v) for i, v in enumerate(ys))
    print(line)
    found = [v for v in ys if v is not None]
    print("кадров %d, найден в %d, смещение %d px (%d dp)" % (len(ys), len(found),
          max(found) - min(found) if found else -1, (max(found) - min(found)) // 2 if found else -1))

main()
