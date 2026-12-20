#!/usr/bin/env python3
"""DESIGN-SYSTEM-V2, этап 2: переводит макеты docs/design/design/screens/*.html на F3b + C1.

Разовый скрипт: применён 2026-12-20 к состоянию d8673633; повторный запуск на уже
переведённых макетах ничего не меняет (кольца и белых заливок уже нет). Оставлен как
воспроизводимый след правок, а не как рабочий инструмент.

Правила (1 dp = 2 px макета):
  * F3b: подложка #64647A, вынос p = 6 dp (12 px), масштаб 1.04, зазор постер → подпись 8 dp (16 px),
    подпись внутри подложки; раскрытая карточка 299×168 — подложка только вокруг постера, масштаб 1.025;
    зазор между карточками G = 18 dp (36 px) и не меньше e_h + 8 dp.
  * C1: кнопки, чипы, пункты rail, строки — заливка #64647A + кант 2 dp #F4F3F8 (inset) вместо белой заливки;
    акцентные кнопки (лаванда) остаются лавандовыми, фокус — внешнее кольцо 2 dp с зазором 2 dp.
  * Главная: подписи под всеми постерами ряда, ритм: первый заголовок 600 → 500 px, второй 1040 → 1024 px.
Запуск: python3 docs/design/lab/apply-stage2.py [--dry]
"""
import glob, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
SCREENS = os.path.join(HERE, '..', 'design', 'screens')
DRY = '--dry' in sys.argv

PLATE = '#64647A'
KANT = '#F4F3F8'
SOFT = '#E6E4EE'
WHITE_FOCUS = r'#FFFFFF(?![0-9A-Fa-f])'


def elem_end(s, i, tag):
    d = 0
    for m in re.finditer(r'<%s\b|</%s>' % (tag, tag), s[i:]):
        d += -1 if m.group(0).startswith('</') else 1
        if d == 0:
            return i + m.end()
    raise ValueError('нет закрывающего </%s>' % tag)


def open_tag_end(s, i):
    return s.index('>', i) + 1


def set_style(tag_html, fn):
    m = re.search(r'style="([^"]*)"', tag_html)
    return tag_html[:m.start(1)] + fn(m.group(1)) + tag_html[m.end(1):]


def recolor_children(html, mapping, skip_bg=True):
    """Меняет цвета текста/иконок внутри html; элементы с собственным background не трогает."""
    def st(m):
        v = m.group(1)
        if skip_bg and 'background' in v:
            return m.group(0)
        for a, b in mapping.items():
            v = re.sub(r'(?<![0-9A-Fa-f])color:%s(?![0-9A-Fa-f])' % re.escape(a), 'color:' + b, v)
        return 'style="%s"' % v

    html = re.sub(r'style="([^"]*)"', st, html)
    for a, b in mapping.items():
        html = re.sub(r'(stroke|fill)="%s"' % re.escape(a), r'\1="%s"' % b, html)
    return html


ON_PLATE = {'#0A0A0F': '#FFFFFF', '#3A3946': SOFT, '#8A889C': SOFT, '#B9B7C6': SOFT, '#CDBFF8': SOFT}

# ---------- 1. подписи в рядах главной ----------
CARD = '<div style="position:relative; width:224px; height:336px; flex:none">'
TITLE_RE = re.compile(r'<div lang="ru" style="position:absolute; left:16px; right:16px; bottom:16px; font-size:24px;[^"]*">([^<]*)</div>')


def add_captions(s, warn):
    out, pos = [], 0
    while True:
        i = s.find(CARD, pos)
        if i < 0:
            out.append(s[pos:])
            break
        e = elem_end(s, i, 'div')
        out.append(s[pos:i])
        card = s[i:e]
        m = TITLE_RE.search(card)
        if not m:
            warn.append('карточка 224×336 без названия внутри постера')
            out.append(card)
        else:
            inner = card[:m.start()] + card[m.end():]
            cap = ('<div lang="ru" style="height:60px; overflow:hidden; font-size:24px; line-height:30px; font-weight:600; '
                   'color:#B9B7C6; display:-webkit-box; -webkit-line-clamp:2; -webkit-box-orient:vertical">%s</div>' % m.group(1))
            out.append('<div style="width:224px; display:flex; flex-direction:column; gap:16px; flex:none">%s%s</div>' % (inner, cap))
        pos = e
    return ''.join(out)


# ---------- 2. кольца карточек → подложка ----------
RING_RE = re.compile(r'<div style="position:absolute; inset:-10px; border:4px solid #FFFFFF; border-radius:[^;"]*; box-shadow:[^"]*"></div>')


def plate_div(radius='36px', z=''):
    return '<div style="position:absolute; %sinset:-12px; border-radius:%s; background:%s"></div>' % (z, radius, PLATE)


def convert_rings(s, warn):
    while True:
        m = RING_RE.search(s)
        if not m:
            return s
        ring_start = m.start()
        p_start = s.rindex('<', 0, ring_start)
        parent_open = s[p_start:ring_start]
        ptag = re.match(r'<(\w+)', parent_open).group(1)
        pst = re.search(r'style="([^"]*)"', parent_open).group(1)
        # строка/кнопка: сам элемент получает ступень + кант
        if ptag in ('button', 'a', 'label') or ('background:' in pst and 'width:100%' in pst):
            pe = elem_end(s, p_start, ptag)
            body = s[ring_start + len(m.group(0)):pe]
            new_open = set_style(parent_open, lambda v: re.sub(r'background:#[0-9A-Fa-f]+', 'background:' + PLATE, v) + '; box-shadow:inset 0 0 0 4px ' + KANT)
            body = recolor_children(body, ON_PLATE)
            new_open = re.sub(r'(?<![0-9A-Fa-f])color:#[0-9A-Fa-f]{6}', 'color:#FFFFFF', new_open, count=1)
            s = s[:p_start] + new_open + body + s[pe:]
            continue
        # постер-контейнер: выясняем, есть ли колонка-обёртка прямо над ним
        w_start = s.rfind('<div', 0, p_start)
        w_open = s[w_start:p_start]
        wrapped = bool(re.fullmatch(r'<div style="[^"]*flex-direction:column[^"]*">', w_open))
        if wrapped:
            we = elem_end(s, w_start, 'div')
            wrapper = s[w_start:we]
            wopen_end = open_tag_end(wrapper, 0)
            w_open_new = set_style(w_open, lambda v: _wrapper_style(v))
            rest = wrapper[wopen_end:].replace(m.group(0), '', 1)
            # подпись = всё после постер-контейнера
            pe_rel = elem_end(rest, rest.index(parent_open) if parent_open in rest else 0, 'div') if parent_open in rest else None
            if pe_rel is None:
                warn.append('не нашёл постер-контейнер в обёртке')
            else:
                cap = rest[pe_rel:]
                cols = [0]

                def cmap(mm):
                    cols[0] += 1
                    return 'color:%s' % ('#FFFFFF' if cols[0] == 1 else SOFT)
                cap = re.sub(r'(?<![0-9A-Fa-f])color:#[0-9A-Fa-f]{6}(?![0-9A-Fa-f])', cmap, cap)
                rest = rest[:pe_rel] + cap
            new = w_open_new + plate_div(z='z-index:-1; ') + rest
            s = s[:w_start] + new + s[we:]
        else:
            # постер без подписи: подложка вокруг постера, масштаб 1.025 (раскрытая) или 1.04
            ce = elem_end(s, p_start, 'div')
            w = re.search(r'width:(\d+)px', parent_open)
            scale = '1.025' if w and int(w.group(1)) >= 500 else '1.04'
            new_open = set_style(parent_open, lambda v: re.sub(r'transform:[^;]*;?\s*', '', v).rstrip('; ') + '; transform:scale(%s)' % scale)
            s = s[:p_start] + new_open + plate_div() + s[ring_start + len(m.group(0)):]


def _wrapper_style(v):
    v = re.sub(r'transform:[^;]*;?\s*', '', v)
    v = re.sub(r'transform-origin:[^;]*;?\s*', '', v)
    v = re.sub(r'gap:\d+px', 'gap:16px', v, count=1)
    return v.rstrip('; ') + '; position:relative; isolation:isolate; transform:scale(1.04)'


# ---------- 2b. прочие кольца: описание, аватары профилей, невидимые кольца ----------
DESC_RING = re.compile(r'<div aria-hidden="true" style="position:absolute; inset:-6px; border:4px solid #FFFFFF; border-radius:28px; box-shadow:[^"]*"></div>')
GHOST_RING = re.compile(r'<(div|span) (?:aria-hidden="true" )?style="position:absolute; inset:-\d+px; border:\d+px solid #FFFFFF00; border-radius:[^;"]*; box-shadow:[^"]*"></\1>')
AVA_RING = re.compile(r'<span style="position:absolute; inset:-11px; border:5px solid #F4F3F8; border-radius:50%; box-shadow:[^"]*"></span>')


def convert_misc_rings(s):
    s = GHOST_RING.sub('', s)
    while True:
        m = DESC_RING.search(s)
        if not m:
            break
        p_start = s.rindex('<', 0, m.start())
        pe = elem_end(s, p_start, 'div')
        op = s[p_start:m.start()]
        body = recolor_children(s[m.end():pe], ON_PLATE)
        op = set_style(op, lambda v: re.sub(r'background:#[0-9A-Fa-f]+', 'background:' + PLATE, v) + ' box-shadow:inset 0 0 0 4px ' + KANT)
        s = s[:p_start] + op + body + s[pe:]
    while True:
        m = AVA_RING.search(s)
        if not m:
            break
        b_start = s.rindex('<button', 0, m.start())
        be = elem_end(s, b_start, 'button')
        b_open_end = open_tag_end(s, b_start)
        op = set_style(s[b_start:b_open_end], lambda v: v.rstrip('; ') + '; position:relative; isolation:isolate; transform:scale(1.04)')
        body = s[b_open_end:be].replace(m.group(0), '', 1)
        body = re.sub(r'transform:scale\(1\.08\);?', '', body)
        body = re.sub(r'(?<![0-9A-Fa-f])color:#F4F3F8', 'color:#FFFFFF', body, count=1)
        s = s[:b_start] + op + plate_div(radius='48px', z='z-index:-1; ') + body + s[be:]
    return s


# ---------- 3. белые заливки → C1 / кольцо вокруг акцентной ----------
FILL_RE = re.compile(r'<(button|div|a|span|label)\b[^>]*style="([^"]*background:%s[^"]*)"[^>]*>' % WHITE_FOCUS)


def accent_labels():
    labels = set()
    for f in glob.glob(os.path.join(SCREENS, '*.html')):
        t = open(f).read()
        for m in re.finditer(r'<button\b[^>]*style="[^"]*background:#C7B6F7[^"]*"[^>]*>', t):
            e = elem_end(t, m.start(), 'button')
            txt = re.sub(r'\s+', ' ', re.sub(r'<[^>]+>', ' ', t[m.start():e])).strip()
            if txt:
                labels.add(txt)
    return labels


def convert_fills(s, accent):
    pos = 0
    while True:
        m = FILL_RE.search(s, pos)
        if not m:
            return s
        st = m.group(2)
        if 'content-box' in st or 'left:calc' in st or ('color:#0A0A0F' not in st and 'transform:scale' not in st and 'box-shadow' not in st):
            pos = m.end()
            continue
        tag = m.group(1)
        e = elem_end(s, m.start(), tag)
        whole = s[m.start():e]
        txt = re.sub(r'\s+', ' ', re.sub(r'<[^>]+>', ' ', whole)).strip()
        op = whole[:m.end() - m.start()]
        body = whole[len(op):]
        is_accent = txt in accent or txt.startswith(('Продолжить ·', 'Продолжить с', 'Смотреть', 'Начать смотреть'))
        if is_accent:
            new_op = set_style(op, lambda v: re.sub(r'background:%s' % WHITE_FOCUS, 'background:#C7B6F7', _drop_shadow(v)) + '; box-shadow:0 0 0 4px #0A0A0F, 0 0 0 8px %s' % KANT)
        else:
            new_op = set_style(op, lambda v: re.sub(r'background:%s' % WHITE_FOCUS, 'background:' + PLATE, _drop_shadow(v)) + '; box-shadow:inset 0 0 0 4px ' + KANT)
            new_op = re.sub(r'(?<![0-9A-Fa-f])color:#0A0A0F', 'color:#FFFFFF', new_op)
            body = recolor_children(body, ON_PLATE)
        s = s[:m.start()] + new_op + body + s[e:]
        pos = m.start() + len(new_op)


def _drop_shadow(v):
    v = re.sub(r'box-shadow:[^;]*(?:\([^)]*\)[^;]*)*;?\s*', '', v)
    return v.rstrip('; ')


# ---------- 4. зазоры и ритм ----------
def tune_layout(s):
    # зазор карточек ряда главной 12 dp → 18 dp
    s = s.replace('display:flex; gap:24px; align-items:flex-start', 'display:flex; gap:36px; align-items:flex-start')
    # вертикальный ритм главной
    if re.search(r'<section style="position:absolute; left:224px; top:600px; right:0">', s):
        s = s.replace('top:600px; right:0">', 'top:500px; right:0">')
        s = s.replace('left:224px; top:1040px; right:0">', 'left:224px; top:1024px; right:0">')
    # зазор подпись: 14/12 px → 16 px у карточек сетки/истории/актёров
    s = re.sub(r'(width:(?:232|196|376|432|176)px; display:flex; flex-direction:column; (?:align-items:center; )?gap:)(?:12|14)px', r'\g<1>16px', s)
    return s


def recolor_field_borders(s):
    # поля ввода: белая рамка фокуса → кант #F4F3F8 (рамка вокруг поля остаётся, заливки нет)
    return re.sub(r'(<(?:label|span)\b[^>]*style="[^"]*border:\d+px solid )#FFFFFF(?![0-9A-Fa-f])', r'\g<1>' + KANT, s)


def main():
    accent = accent_labels()
    changed, warns = [], {}
    for f in sorted(glob.glob(os.path.join(SCREENS, '*.html'))):
        s0 = open(f).read()
        warn = []
        s = add_captions(s0, warn)
        s = convert_rings(s, warn)
        s = convert_misc_rings(s)
        s = convert_fills(s, accent)
        s = recolor_field_borders(s)
        s = tune_layout(s)
        if s != s0:
            changed.append(os.path.basename(f))
            if not DRY:
                open(f, 'w').write(s)
        if warn:
            warns[os.path.basename(f)] = warn
    print('изменено файлов:', len(changed))
    print('\n'.join(changed))
    for k, v in warns.items():
        print('ВНИМАНИЕ', k, v)


if __name__ == '__main__':
    main()
