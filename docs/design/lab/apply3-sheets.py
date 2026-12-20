#!/usr/bin/env python3
"""Снимает «до/после» итерации 3 (фокус внутри габарита) и собирает сводный лист.

«До» — состояние f631a185 (этап 2, git archive), «после» — текущие макеты. Нужны firefox, git, Pillow.
Запуск из корня репозитория: python3 docs/design/lab/apply3-sheets.py
Выход: docs/reviews/DESIGN-SYSTEM-V2/apply3/{before,after}-<экран>.png, sheet-apply3.png, crop-details-movie.png (кнопка героя 1:1).
"""
import os, subprocess, tempfile
from PIL import Image, ImageDraw, ImageFont

ROOT = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], text=True).strip()
SCR = 'docs/design/design/screens'
OUT = os.path.join(ROOT, 'docs/reviews/DESIGN-SYSTEM-V2/apply3')
BASE = 'f631a185'
SCREENS = [('details-movie', 'Карточка фильма'), ('home', 'Главная'), ('catalog', 'Каталог'), ('settings', 'Настройки'),
           ('dialog-catalog-filters', 'Диалог фильтров')]
os.makedirs(OUT, exist_ok=True)


def shot(path, png):
    subprocess.run(['firefox', '--headless', '--screenshot', png, '--window-size=1920,1080', 'file://' + path],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120)


def font(n):
    for p in ('/usr/share/fonts/TTF/DejaVuSans-Bold.ttf', '/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf'):
        if os.path.exists(p):
            return ImageFont.truetype(p, n)
    return ImageFont.load_default()


with tempfile.TemporaryDirectory() as tmp:
    subprocess.run(['git', 'archive', BASE, SCR, 'docs/design/brand', '--format=tar', '-o', os.path.join(tmp, 's.tar')], cwd=ROOT, check=True)
    subprocess.run(['tar', '-xf', os.path.join(tmp, 's.tar'), '-C', tmp], check=True)
    for n, _ in SCREENS:
        shot(os.path.join(tmp, SCR, n + '.html'), os.path.join(OUT, 'before-%s.png' % n))
        shot(os.path.join(ROOT, SCR, n + '.html'), os.path.join(OUT, 'after-%s.png' % n))

sheet = Image.new('RGB', (1920, 540 * len(SCREENS)), (0, 0, 0))
d = ImageDraw.Draw(sheet)
for r, (n, title) in enumerate(SCREENS):
    for c, kind in enumerate(('before', 'after')):
        im = Image.open(os.path.join(OUT, '%s-%s.png' % (kind, n))).convert('RGB').resize((960, 540), Image.LANCZOS)
        sheet.paste(im, (c * 960, r * 540))
        lab = '%s · %s' % (title, 'до (этап 2)' if kind == 'before' else 'после')
        d.rectangle((c * 960 + 8, r * 540 + 8, c * 960 + 24 + 13 * len(lab), r * 540 + 40), fill=(0, 0, 0))
        d.text((c * 960 + 16, r * 540 + 12), lab, fill=(255, 255, 255), font=font(18))
sheet.save(os.path.join(OUT, 'sheet-apply3.png'))
# кнопки героя карточки фильма крупно: до | после (область кнопки подбирается по кадру «после»)
box = (200, 560, 1000, 760)
a = Image.open(os.path.join(OUT, 'before-details-movie.png')).convert('RGB').crop(box)
b = Image.open(os.path.join(OUT, 'after-details-movie.png')).convert('RGB').crop(box)
cr = Image.new('RGB', (box[2] - box[0], 2 * (box[3] - box[1]) + 4), (60, 60, 60))
cr.paste(a, (0, 0)); cr.paste(b, (0, box[3] - box[1] + 4))
cr.save(os.path.join(OUT, 'crop-details-movie.png'))
print('готово')
