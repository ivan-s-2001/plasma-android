#!/usr/bin/env python3
"""Снимает «до/после» 10 ключевых макетов и собирает сводные листы (этап 2).

«До» — из состояния d8673633 (git show), «после» — текущие макеты. Нужны firefox, git, Pillow.
Запуск из корня репозитория: python3 docs/design/lab/apply-sheets.py [--after-only]
Выход: docs/reviews/DESIGN-SYSTEM-V2/apply/{before,after}-<экран>.png, sheet-apply-1.png, sheet-apply-2.png.
"""
import os, subprocess, sys, tempfile
from PIL import Image, ImageDraw, ImageFont

ROOT = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], text=True).strip()
SCR = 'docs/design/design/screens'
OUT = os.path.join(ROOT, 'docs/reviews/DESIGN-SYSTEM-V2/apply')
BASE = 'd8673633'
SCREENS = [('home', 'Главная'), ('catalog', 'Каталог'), ('search-results', 'Поиск'), ('details-movie', 'Карточка фильма'),
           ('details-series', 'Карточка сериала'), ('player-releases', 'Раздачи в плеере'), ('settings', 'Настройки'),
           ('settings-catalog-tmdb', 'Источники TMDB'), ('profile-pick', 'Профили'), ('dialog-catalog-filters', 'Диалог')]
AFTER_ONLY = '--after-only' in sys.argv


def shot(path, png):
    subprocess.run(['firefox', '--headless', '--screenshot', png, '--window-size=1920,1080', 'file://' + path],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120)


def font(n):
    for p in ('/usr/share/fonts/TTF/DejaVuSans-Bold.ttf', '/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf'):
        if os.path.exists(p):
            return ImageFont.truetype(p, n)
    return ImageFont.load_default()


with tempfile.TemporaryDirectory() as tmp:
    if not AFTER_ONLY:
        subprocess.run(['git', 'archive', BASE, SCR, 'docs/design/brand', '--format=tar', '-o', os.path.join(tmp, 's.tar')], cwd=ROOT, check=True)
        subprocess.run(['tar', '-xf', os.path.join(tmp, 's.tar'), '-C', tmp], check=True)
    for n, _ in SCREENS:
        if not AFTER_ONLY:
            shot(os.path.join(tmp, SCR, n + '.html'), os.path.join(OUT, 'before-%s.png' % n))
        shot(os.path.join(ROOT, SCR, n + '.html'), os.path.join(OUT, 'after-%s.png' % n))

for k in (0, 1):
    part = SCREENS[k * 5:(k + 1) * 5]
    sheet = Image.new('RGB', (1920, 540 * len(part)), (0, 0, 0))
    d = ImageDraw.Draw(sheet)
    for r, (n, title) in enumerate(part):
        for c, kind in enumerate(('before', 'after')):
            im = Image.open(os.path.join(OUT, '%s-%s.png' % (kind, n))).convert('RGB').resize((960, 540), Image.LANCZOS)
            sheet.paste(im, (c * 960, r * 540))
            lab = '%s · %s' % (title, 'до' if kind == 'before' else 'после')
            d.rectangle((c * 960 + 8, r * 540 + 8, c * 960 + 24 + 13 * len(lab), r * 540 + 40), fill=(0, 0, 0))
            d.text((c * 960 + 16, r * 540 + 12), lab, fill=(255, 255, 255), font=font(18))
    sheet.save(os.path.join(OUT, 'sheet-apply-%d.png' % (k + 1)))
print('готово')
