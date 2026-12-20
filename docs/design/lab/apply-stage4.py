#!/usr/bin/env python3
"""DESIGN-SYSTEM-V2, итерация 4: карточка постера в фокусе — K2 (решение владельца 2026-12-20).

Макеты docs/design/design/screens/*.html. Повторный запуск ничего не меняет (подложки уже нет).
K2 (1 dp = 2 px макета): подложка F3b убирается; постер (или круг аватара) поднимается на 4 dp (translateY -8px)
и масштабируется (1.04; раскрытая 598×336 — 1.025), поверх постера — inset-кант 2 dp #F4F3F8 + 1 dp rgba(10,10,15,.55);
слот и подпись не двигаются. Подъём 8 px ≥ (масштаб − 1)·h/2 для всех постеров макетов, поэтому зазор постер → подпись
в фокусе не меньше покоя (16 px = 8 dp).
Запуск из корня: python3 docs/design/lab/apply-stage4.py [--dry]
"""
import glob, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
SCREENS = os.path.join(HERE, '..', 'design', 'screens')
DRY = '--dry' in sys.argv
LIFT = 8
RING = 'box-shadow:inset 0 0 0 4px #F4F3F8, inset 0 0 0 6px rgba(10,10,15,.55)'
PLATE = re.compile(r'<div style="[^"]*inset:\s*-\d+px[^"]*background:#64647A[^"]*"></div>')


def elem_end(s, i, tag):
    d = 0
    for m in re.finditer(r'<%s\b|</%s>' % (tag, tag), s[i:]):
        d += -1 if m.group(0).startswith('</') else 1
        if d == 0:
            return i + m.end()
    raise ValueError(tag)


def tag_at(s, i):
    return re.match(r'<(\w+)', s[i:]).group(1)


def style_span(s, i):
    e = s.index('>', i)
    m = re.search(r'style="([^"]*)"', s[i:e])
    return i + m.start(1), i + m.end(1)


def card_at(s, pm):
    """Начало элемента-карточки: ближайший предок плашки."""
    k = pm.start()
    while True:
        k = max(s.rfind('<div', 0, k), s.rfind('<button', 0, k), s.rfind('<span', 0, k))
        t = tag_at(s, k)
        if elem_end(s, k, t) > pm.start():
            return k, t


def patch(s):
    n = 0
    while True:
        pm = PLATE.search(s)
        if not pm:
            return s, n
        ci, ct = card_at(s, pm)
        ce = elem_end(s, ci, ct)
        s = s[:pm.start()] + s[pm.end():]
        ce -= pm.end() - pm.start()
        a, b = style_span(s, ci)
        st = s[a:b]
        m = re.search(r';?\s*transform:\s*scale\(([0-9.]+)\)', st)
        scale = m.group(1)
        st2 = st.replace(m.group(0), '').replace('isolation:isolate', '')
        st2 = re.sub(r';\s*;', ';', st2).strip().rstrip(';').strip()
        open_end = s.index('>', ci) + 1
        # постер: у раскрытой/одиночной карточки — сама карточка (первый ребёнок — слой inset:0), иначе первый ребёнок
        first = re.compile(r'\s*<(div|span)\b').match(s, open_end)
        fa, fb = style_span(s, first.start() + (len(first.group(0)) - len(first.group(0).lstrip())))
        poster_is_card = 'inset:0' in s[fa:fb] and 'width' in st2 and 'height' in st2
        tr = 'transform:translateY(-%dpx) scale(%s); z-index:2' % (LIFT, scale)
        if poster_is_card:
            new_st = st2 + '; ' + tr
            s = s[:a] + new_st + s[b:]
            ce += len(new_st) - len(st)
            radius = re.search(r'border-radius:([^;"]+)', s[fa + len(new_st) - len(st):fb + len(new_st) - len(st)]).group(1)
            close = ce - len('</%s>' % ct)
            ring = '<div style="position:absolute; inset:0; border-radius:%s; %s; pointer-events:none"></div>' % (radius, RING)
            s = s[:close] + ring + s[close:]
        else:
            s = s[:a] + st2 + s[b:]
            delta = len(st2) - len(st)
            fs = first.start() + (len(first.group(0)) - len(first.group(0).lstrip())) + delta
            pt = tag_at(s, fs)
            pe = elem_end(s, fs, pt)
            pa, pb = style_span(s, fs)
            pst = s[pa:pb].rstrip().rstrip(';')
            inner = re.search(r'<(?:div|span)\b[^>]*style="[^"]*inset:0[^"]*"', s[fs:pe])
            radius = re.search(r'border-radius:([^;"]+)', inner.group(0)).group(1)
            s = s[:pa] + pst + '; ' + tr + s[pb:]
            pe += len('; ' + tr) + (len(pst) - (pb - pa))
            close = pe - len('</%s>' % pt)
            ring = '<div style="position:absolute; inset:0; border-radius:%s; %s; pointer-events:none"></div>' % (radius, RING)
            s = s[:close] + ring + s[close:]
        n += 1


def main():
    tot = files = 0
    for p in sorted(glob.glob(os.path.join(SCREENS, '*.html'))):
        s = open(p, encoding='utf-8').read()
        s2, n = patch(s)
        if n:
            files += 1; tot += n
            if not DRY:
                open(p, 'w', encoding='utf-8').write(s2)
    print('карточек: %d в %d макетах%s' % (tot, files, ' (dry)' if DRY else ''))


if __name__ == '__main__':
    main()
