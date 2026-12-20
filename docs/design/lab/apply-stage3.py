#!/usr/bin/env python3
"""DESIGN-SYSTEM-V2, итерация 3: фокус внутри габарита элемента (макеты docs/design/design/screens/*.html).

Применён 2026-12-20 к состоянию f631a185 + 00e02e0a. Повторный запуск ничего не меняет.
Правки (1 dp = 2 px макета):
  1. scale в стиле убирается у всего, кроме карточек постера (подложка #64647A с inset:-N или актёр с кругом);
  2. акцентная кнопка в фокусе — вариант A2: заливка #DDD2FB, inset-кант 2 dp #2B2645 вместо кольца с зазором;
  3. текст в подложке с inset-кантом: горизонтальный отступ ≥ радиуса скругления — padding-left/right
     добавляется inline (замер по реальной раскладке Firefox через Marionette, как check-focus-rules.py).
Запуск из корня: python3 docs/design/lab/apply-stage3.py [--dry]
Подписи карточек у края подложки (T2) этим скриптом не правятся: ждут выбора варианта карточки.
"""
import glob, importlib.util, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
SCREENS = os.path.join(HERE, '..', 'design', 'screens')
DRY = '--dry' in sys.argv

spec = importlib.util.spec_from_file_location('chk', os.path.join(HERE, 'check-focus-rules.py'))
chk = importlib.util.module_from_spec(spec)
spec.loader.exec_module(chk)

PLATE = re.compile(r'^\s*<div style="[^"]*inset:\s*-\d+px[^"]*background:#64647A[^"]*"></div>')
TAG = re.compile(r'<([A-Za-z][\w-]*)\b((?:[^>"\']|"[^"]*"|\'[^\']*\')*)>')


def strip_scale(s, name):
    out = []
    for m in re.finditer(r'<(\w+)\b[^>]*?style="([^"]*)"[^>]*>', s):
        st = m.group(2)
        if 'transform:scale(' not in st or PLATE.match(s[m.end():m.end() + 500]):
            continue
        if name == 'details-desc-sheet' and 'width:176px' in st:       # актёр: карточка с кругом
            continue
        if name == 'sync-indicator-home' and 'width:224px; height:336px' in st:  # карточка постера (скелет)
            continue
        st2 = re.sub(r'^\s*;\s*', '', re.sub(r';?\s*transform:\s*scale\([0-9.]+\)', '', st, count=1))
        out.append((m.start(2), m.end(2), st2))
    for a, b, t in reversed(out):
        s = s[:a] + t + s[b:]
    return s


def accent(s):
    def r(m):
        st = m.group(1).replace('background:#C7B6F7', 'background:#DDD2FB')
        return 'style="%s"' % st.replace('box-shadow:0 0 0 4px #0A0A0F, 0 0 0 8px #F4F3F8', 'box-shadow:inset 0 0 0 4px #2B2645')
    s = re.sub(r'style="([^"]*box-shadow:0 0 0 4px #0A0A0F, 0 0 0 8px #F4F3F8[^"]*)"', r, s)
    return s.replace('.primary.focused, .primary:focus-visible { background: var(--plasma); color: var(--bg); box-shadow: 0 0 0 4px var(--bg), 0 0 0 8px var(--focus-rim); }',
                     '.primary.focused, .primary:focus-visible { background: #DDD2FB; color: var(--bg); box-shadow: inset 0 0 0 4px #2B2645; }')


MEASURE = r"""
const out=[]; const px=2;
const all=[...document.querySelectorAll('*')];
all.forEach((el,i)=>{
  if(el instanceof SVGElement) return;
  const cs=getComputedStyle(el);
  const rim=/inset/.test(cs.boxShadow)&&/rgb\((244, 243, 248|43, 38, 69)\)/.test(cs.boxShadow);
  const r=el.getBoundingClientRect();
  const pill=(el.tagName==='BUTTON'||el.tagName==='A')&&(parseFloat(cs.borderTopLeftRadius)||0)>=r.height/2-1&&r.height>0;   // кнопки-пилюли: отступы не зависят от фокуса
  if(!rim&&!pill) return;
  const rad=Math.min(parseFloat(cs.borderTopLeftRadius)||0,r.height/2,r.width/2)/px;
  if(Math.abs(r.width-r.height)<2*px&&rad>=r.width/px/2-.5) return;
  const w=document.createTreeWalker(el,NodeFilter.SHOW_TEXT); let n, rs=[];
  while(n=w.nextNode()){ if(!n.textContent.trim())continue; const pe=n.parentElement; if(pe.scrollWidth>pe.clientWidth+1){ rs.push(pe.getBoundingClientRect()); continue; } const rg=document.createRange(); rg.selectNodeContents(n); rs.push(...rg.getClientRects()); }
  el.querySelectorAll('svg').forEach(s=>rs.push(s.getBoundingClientRect()));
  if(!rs.length) return;
  const hl=Math.min(...rs.map(t=>(t.left-r.left)/px)), hr=Math.min(...rs.map(t=>(r.right-t.right)/px));
  const dl=Math.max(0,rad-hl), dr=Math.max(0,rad-hr);
  if(dl>.01||dr>.01) out.push([i, dl*px, dr*px, parseFloat(cs.paddingLeft), parseFloat(cs.paddingRight)]);
});
return out;
"""


def add_padding(s, fixes):
    tags = [m for m in TAG.finditer(re.sub(r'<!--.*?-->', lambda m: ' ' * len(m.group(0)), s, flags=re.S))]
    # теги script/style внутри не содержат «<буква» (проверено на 111 макетах: число тегов = числу элементов DOM)
    for i, dl, dr, pl, pr in sorted(fixes, reverse=True):
        m = tags[i]
        attrs = m.group(2)
        extra = ''
        if dl > .01:
            extra += 'padding-left:%gpx;' % (pl + dl)
        if dr > .01:
            extra += 'padding-right:%gpx;' % (pr + dr)
        sm = re.search(r'style="([^"]*)"', attrs)
        if sm:
            st = sm.group(1).rstrip()
            st = st + ('' if st.endswith(';') else ';') + ' ' + extra.rstrip(';')
            new = attrs[:sm.start(1)] + st + attrs[sm.end(1):]
        else:
            new = attrs + ' style="%s"' % extra.rstrip(';')
        s = s[:m.start(2)] + new + s[m.end(2):]
    return s


def main():
    ff = chk.FF()
    changed = 0
    try:
        for p in sorted(glob.glob(os.path.join(SCREENS, '*.html'))):
            name = os.path.basename(p)[:-5]
            if name.startswith('phone-'):
                continue
            s0 = open(p).read()
            s = accent(strip_scale(s0, name))
            for _ in range(3):
                tmp = p + '.tmp.html'
                open(tmp, 'w').write(s)
                try:
                    ff.get('file://' + os.path.abspath(tmp))
                    fixes = ff.js(MEASURE)
                finally:
                    os.remove(tmp)
                if not fixes:
                    break
                s = add_padding(s, fixes)
            if s != s0:
                changed += 1
                if not DRY:
                    open(p, 'w').write(s)
    finally:
        ff.close()
    print('изменено макетов:', changed, '(--dry: файлы не записаны)' if DRY else '')


if __name__ == '__main__':
    main()
