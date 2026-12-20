#!/usr/bin/env python3
"""Проверка правила итерации 3 (DESIGN-SYSTEM-V2) по макетам docs/design/design/screens/*.html.

Правило: фокус не выходит за габарит элемента в покое; текст в подложке держит отступ от края
≥ радиус скругления по горизонтали и ≥ 4 dp по вертикали. Проверяется по реальной раскладке Firefox
(Marionette, без selenium): внешние тени и outline, transform: scale у всего, кроме карточек постера,
отступы текста у подложек с inset-кантом (кнопки, строки, чипы) и у подложек карточек.
Круглые кнопки (радиус = полуразмер): горизонтальное правило невыполнимо, проверяются углы значка (svg) внутри круга с запасом 4 dp; глифы «+»/«−» без svg не проверяются (рамка строки текста шире глифа).
Итерация 5: зазор заголовок ряда → постер в фокусе ≥ 8 dp (k2-gap-heading).
Итерация 4 (K2): постер в фокусе с кантом — зазор до подписи и соседей ≥ 8 dp, постер внутри контейнера с overflow; scale допустим у постера с кантом.
Итерация 5 (A3): проверка ВЫЧИСЛЕННЫХ цветов фокуса (getComputedStyle background / color / box-shadow, цвет значков и текста внутри) против заявленных значений:
C1 — заливка #64647A, текст #FFFFFF (внутри допустимы #E6E4EE, textPrimary #F4F3F8 и success #46D3 9A у счётчика сидов; бейджи со своей заливкой и белые декоративные точки не проверяются), кант 2 dp #F4F3F8 inset; A3 — заливка #F4F3F8, текст и значок #4D3F9E, кант 2 dp #4D3F9E inset.
Причина: в итерации 3 лаборатория описывала A3 как off-white, а CSS не применялся (`.acc{…!important}` перебивал), DOM-проверка мерила только габарит.
Запуск из корня репозитория: python3 tools/check-focus-rules.py [--only home,catalog] [--cards] [--lab[=путь/к/focus.html]]
--lab — вместо макетов проверяет сцены лаборатории focus.html (A0…A3, C1) по таблице заявленных значений LAB_EXPECT; лаборатория вне git: local/archive/design-system-v2/lab/.
По умолчанию нарушения подложек карточек (card-text-*) выводятся отдельным счётчиком и не дают код 1:
выбор варианта карточки (подложка T2 или карточка без подложки K) за владельцем; с --cards дают.
Код выхода 1, если есть нарушения остальных правил. Нужен firefox в PATH.
"""
import glob, json, os, socket, subprocess, sys, tempfile, time

class FF:
    def __init__(self, w=1920, h=1080):
        self.prof = tempfile.mkdtemp(prefix='ffprof')
        self.p = subprocess.Popen(['firefox','--headless','--marionette','--no-remote','--profile',self.prof,'--window-size=%d,%d'%(w,h)],
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(100):
            try:
                self.s = socket.create_connection(('127.0.0.1',2828)); break
            except OSError: time.sleep(0.3)
        self.buf=b''; self._recv(); self.id=0
        self.cmd('WebDriver:NewSession',{'capabilities':{}})
        self.cmd('WebDriver:SetWindowRect',{'width':w,'height':h})
    def _recv(self):
        while b':' not in self.buf: self.buf+=self.s.recv(65536)
        n,rest=self.buf.split(b':',1); n=int(n)
        while len(rest)<n: rest+=self.s.recv(65536)
        self.buf=rest[n:]; return json.loads(rest[:n])
    def cmd(self,name,params=None):
        self.id+=1; m=json.dumps([0,self.id,name,params or {}]).encode()
        self.s.sendall(str(len(m)).encode()+b':'+m); r=self._recv()
        if r[2]: raise RuntimeError(r[2])
        return r[3]
    def get(self,url): self.cmd('WebDriver:Navigate',{'url':url})
    def js(self,script,args=None):
        return self.cmd('WebDriver:ExecuteScript',{'script':script,'args':args or [],'sandbox':'default'})['value']
    def close(self):
        try: self.cmd('Marionette:Quit')
        except Exception: pass
        self.p.kill()


JS = r"""
const R=[];
const px=2;
const isPlate=el=>{const s=el.getAttribute('style')||'';return /inset:\s*-\d+px/.test(s)&&/#64647A/i.test(s)};
const isRing=c=>/rgba\(10, 10, 15, 0\.55\)/.test(getComputedStyle(c).boxShadow)&&/rgb\(244, 243, 248\)/.test(getComputedStyle(c).boxShadow);
const nm=el=>el.tagName.toLowerCase()+' «'+(el.textContent||'').trim().replace(/\s+/g,' ').slice(0,22)+'»';
const txt=(e,skip)=>{const w=document.createTreeWalker(e,NodeFilter.SHOW_TEXT);let n,rs=[];
  while(n=w.nextNode()){if(!n.textContent.trim())continue;if(skip&&skip(n.parentElement))continue;const pe=n.parentElement;if(pe.scrollWidth>pe.clientWidth+1){rs.push(pe.getBoundingClientRect());continue;}const rg=document.createRange();rg.selectNodeContents(n);rs.push(...rg.getClientRects());}
  e.querySelectorAll('svg').forEach(s=>{if(!skip||!skip(s))rs.push(s.getBoundingClientRect())});return rs;};
let nFocus=0, nCards=0, minV=99, nK2=0, minK2=99, minN=99, minH=99;
for(const el of document.querySelectorAll('body *')){
  if(el instanceof SVGElement) continue;
  const cs=getComputedStyle(el);
  const card=[...el.children].some(isPlate);
  const k2=[...el.children].some(isRing);
  if(cs.boxShadow&&cs.boxShadow!=='none'){
    const parts=cs.boxShadow.split(/,(?![^(]*\))/).map(s=>s.trim());
    if(parts.some(p=>!/inset/.test(p)&&!/ 0px 0px 0px 0px$/.test(p))) R.push(['shadow',nm(el),cs.boxShadow]);
  }
  if(cs.outlineStyle!=='none'&&parseFloat(cs.outlineWidth)>0) R.push(['outline',nm(el),cs.outline]);
  if(cs.transform&&cs.transform!=='none'){const m=cs.transform.match(/matrix\(([^)]+)\)/),a=m?+m[1].split(',')[0]:1; if(Math.abs(a-1)>1e-3&&!card&&!k2&&!(el.tagName==='DIV'&&el.getAttribute('style')&&/border-radius:50%/.test(el.innerHTML.slice(0,200)))) R.push(['scale',nm(el),a]);}
  // подложки с текстом: кнопки/строки/чипы с inset-кантом
  const rimOrPill=(/inset/.test(cs.boxShadow)&&/rgb\((244, 243, 248|43, 38, 69)\)/.test(cs.boxShadow))||((el.tagName==='BUTTON'||el.tagName==='A')&&(parseFloat(cs.borderTopLeftRadius)||0)>=el.getBoundingClientRect().height/2-1&&el.getBoundingClientRect().height>0);
  if(rimOrPill){
    nFocus++;
    const r=el.getBoundingClientRect(); const rad=Math.min(parseFloat(cs.borderTopLeftRadius)||0,r.height/2,r.width/2)/px;
    const circle=Math.abs(r.width-r.height)<2*px&&rad>=r.width/px/2-.5;
    (circle?[...el.querySelectorAll('svg')].map(s=>s.getBoundingClientRect()):txt(el)).forEach(t=>{ const v=Math.min(t.top-r.top,r.bottom-t.bottom)/px, h=Math.min(t.left-r.left,r.right-t.right)/px;
      if(circle){const cx=(r.left+r.right)/2,cy=(r.top+r.bottom)/2,d=Math.hypot(Math.max(Math.abs(t.left-cx),Math.abs(t.right-cx)),Math.max(Math.abs(t.top-cy),Math.abs(t.bottom-cy)))/px; if(d>rad-4+.01) R.push(['text-circle',nm(el),'угол значка '+(rad-d).toFixed(1)+' dp от края']); return;}
      minV=Math.min(minV,v);
      if(h<rad-.01) R.push(['text-h',nm(el),'отступ '+h.toFixed(1)+' < R '+rad.toFixed(1)+' dp']);
      else if(v<4-.01) R.push(['text-v',nm(el),'по вертикали '+v.toFixed(1)+' < 4 dp']); });
  }
  // K2: постер с кантом — зазор до подписи ≥ 8 dp, до соседей ≥ 8 dp, внутри контейнеров с overflow
  if(k2){
    nK2++; const pr=el.getBoundingClientRect();
    const rowEl=el.parentElement; const nx=el.nextElementSibling; const cardEl=(nx&&nx.textContent.trim()&&el.parentElement.children.length<=3)?el.parentElement:el;
    const par=cardEl.parentElement;
    if(cardEl!==el){ [...cardEl.children].filter(c=>c!==el).forEach(c=>{ if(!c.textContent.trim()) return; const g=(c.getBoundingClientRect().top-pr.bottom)/px; if(g<8-.05) R.push(['k2-gap-caption',nm(c),'зазор постер → подпись '+g.toFixed(1)+' < 8 dp']); minK2=Math.min(minK2,g); }); }
    if(par) [...par.children].forEach(sb=>{ if(sb===cardEl) return; const cs2=getComputedStyle(sb); if(cs2.position==='absolute'||cs2.display==='none') return; const r=sb.getBoundingClientRect(); if(!r.width||r.height<100) return; const dx=Math.max(r.left-pr.right,pr.left-r.right)/px, dy=Math.max(r.top-pr.bottom,pr.top-r.bottom)/px, g=Math.max(dx,dy); if(g<8-.05) R.push(['k2-gap-neighbor',nm(sb),'зазор до соседа '+g.toFixed(1)+' < 8 dp']); minN=Math.min(minN,g); });
    // заголовок ряда выше: зазор заголовок → постер в фокусе (с подъёмом и масштабом) ≥ 8 dp
    for(let a=el;a&&a!==document.body;a=a.parentElement){ const h=[...(a.parentElement?a.parentElement.children:[])].filter(c=>c!==a&&/^H[1-6]$/.test(c.tagName)&&c.getBoundingClientRect().bottom<=pr.top+1&&c.getBoundingClientRect().right>pr.left).pop(); if(h){ const g=(pr.top-h.getBoundingClientRect().bottom)/px; minH=Math.min(minH,g); if(g<8-.05) R.push(['k2-gap-heading',nm(h),'зазор заголовок ряда → постер в фокусе '+g.toFixed(1)+' < 8 dp']); break; } }
    const tf=el.style.transform; el.style.transform='none'; const rr=el.getBoundingClientRect(); el.style.transform=tf;
    for(let a=el.parentElement;a&&a!==document.body;a=a.parentElement){ const o=getComputedStyle(a); if(o.overflow!=='visible'){ const r=a.getBoundingClientRect(); const out=q=>q.left<r.left-.5||q.right>r.right+.5||q.top<r.top-.5||q.bottom>r.bottom+.5; if(out(pr)&&!out(rr)) R.push(['k2-clip',nm(el),'постер в фокусе выходит за контейнер с overflow (в покое помещался)']); break; } }
  }
  // карточки с подложкой: подпись внутри подложки (исключая постер = ребёнок с overflow:hidden)
  if(card){
    nCards++; const pl=[...el.children].find(isPlate), pr=pl.getBoundingClientRect(); const rad=parseFloat(getComputedStyle(pl).borderTopLeftRadius)/px/(pr.width/pl.offsetWidth||1);
    const poster=[...el.children].find(c=>c!==pl&&getComputedStyle(c).overflow==='hidden');
    const isIn=x=>poster&&poster.contains(x);
    el.querySelectorAll('*').forEach(c=>{ if(isIn(c)||c===poster||c===pl||c.children.length) return; if(!c.textContent.trim()) return;
      txt(c).forEach(t=>{ const h=Math.min(t.left-pr.left,pr.right-t.right)/px/(pr.width/pl.offsetWidth||1), v=(pr.bottom-t.bottom)/px/(pr.width/pl.offsetWidth||1);
        if(h<rad-.05) R.push(['card-text-h',nm(c),'отступ '+h.toFixed(1)+' < R '+rad.toFixed(1)+' dp']);
        else if(v<4-.05) R.push(['card-text-v',nm(c),'по вертикали '+v.toFixed(1)+' < 4 dp']); }); });
  }
}
return {R,nFocus,nCards,minV,nK2,minK2,minN,minH};
"""

# Проверка цвета. Заявленные пары (rgb в формате getComputedStyle). mode: 'screen' — по цвету канта, 'lab' — по классу va0…va3 предка.
COLOR_JS = r"""
const mode=arguments[0], EXP=arguments[1];
const R=[]; let n=0;
const nm=el=>el.tagName.toLowerCase()+' «'+(el.textContent||'').trim().replace(/\s+/g,' ').slice(0,22)+'»';
const RIM4=sh=>{const m=sh.match(/(rgb\([^)]+\)) 0px 0px 0px 4px inset/);return m?m[1]:null};
const ownFill=(n,el)=>{for(let a=n;a&&a!==el;a=a.parentElement){const m=getComputedStyle(a).backgroundColor.match(/rgba?\(([^)]+)\)/);if(m){const p=m[1].split(',').map(Number);if((p.length<4||p[3]>0.1))return true;}}return false;};
const inner=(el,okSet)=>{const bad=new Set();
  const w=document.createTreeWalker(el,NodeFilter.SHOW_TEXT);let t;while(t=w.nextNode()){if(!t.textContent.trim())continue;const c=getComputedStyle(t.parentElement).color;if(okSet.includes(c)||/^rgba\(255, 255, 255, /.test(c)||ownFill(t.parentElement,el))continue;bad.add('текст '+c+' «'+t.textContent.trim().slice(0,20)+'»');}
  el.querySelectorAll('svg').forEach(s=>{if(ownFill(s,el))return;const cs=getComputedStyle(s);const c=s.getAttribute('stroke')&&s.getAttribute('stroke')!=='none'&&s.getAttribute('stroke')!=='currentColor'?hex(s.getAttribute('stroke')):cs.color;if(!okSet.includes(c))bad.add('значок '+c);});
  return [...bad];};
const hex=h=>{h=h.replace('#','');return 'rgb('+[0,2,4].map(i=>parseInt(h.slice(i,i+2),16)).join(', ')+')'};
const check=(el,exp,tag)=>{n++;const cs=getComputedStyle(el);const bad=[];
  if(cs.backgroundColor!==exp.bg)bad.push('заливка '+cs.backgroundColor+' ≠ '+exp.bg);
  if(cs.color!==exp.color)bad.push('цвет текста '+cs.color+' ≠ '+exp.color);
  exp.shadow.forEach(x=>{if(!cs.boxShadow.includes(x))bad.push('box-shadow «'+cs.boxShadow+'» без «'+x+'»')});
  inner(el,exp.inner||[exp.color]).forEach(b=>bad.push('внутри: '+b+' (ждали '+(exp.inner||[exp.color]).join('|')+')'));
  if(bad.length)R.push([tag,nm(el),bad.join('; ')]);};
if(mode==='screen'){
  for(const el of document.querySelectorAll('body *')){
    if(el instanceof SVGElement)continue;
    const cs=getComputedStyle(el); if(/rgba\(10, 10, 15, 0\.55\)/.test(cs.boxShadow))continue; const rim=RIM4(cs.boxShadow); if(!rim)continue;
    if(EXP[rim]) check(el,EXP[rim],'color-'+EXP[rim].name);
    else if(/rgb\((244, 243, 248|77, 63, 158|43, 38, 69)\)/.test(rim)||cs.backgroundColor==='rgb(221, 210, 251)') R.push(['color-unknown-rim',nm(el),'кант '+rim+', заливка '+cs.backgroundColor+' — нет в таблице заявленных']);
  }
}else{
  for(const el of document.querySelectorAll('.f.bt,.f.chp')){
    const va=(el.closest('[class*=va]')||{className:''}).className.match(/va(\d)/);
    const acc=el.classList.contains('acc');
    const e=acc?(va&&EXP['va'+va[1]]):EXP.c1;
    if(!e){R.push(['color-lab-noexp',nm(el),'нет заявленных значений для '+(va?va[0]:'без va')]);continue;}
    check(el,e,'color-lab-'+(acc?'va'+va[1]:'c1'));
  }
}
return {R,n};
"""
SCREEN_EXPECT = {
    'rgb(244, 243, 248)': dict(name='C1', bg='rgb(100, 100, 122)', color='rgb(255, 255, 255)', shadow=['rgb(244, 243, 248) 0px 0px 0px 4px inset'], inner=['rgb(255, 255, 255)', 'rgb(230, 228, 238)', 'rgb(244, 243, 248)', 'rgb(70, 211, 154)']),
    'rgb(77, 63, 158)': dict(name='A3', bg='rgb(244, 243, 248)', color='rgb(77, 63, 158)', shadow=['rgb(77, 63, 158) 0px 0px 0px 4px inset']),
}
LAB_EXPECT = {
    'c1': dict(bg='rgb(100, 100, 122)', color='rgb(255, 255, 255)', shadow=['rgb(244, 243, 248) 0px 0px 0px 4px inset']),
    'va0': dict(bg='rgb(199, 182, 247)', color='rgb(10, 10, 15)', shadow=['rgb(244, 243, 248) 0px 0px 0px 8px']),
    'va1': dict(bg='rgb(199, 182, 247)', color='rgb(10, 10, 15)', shadow=['rgb(244, 243, 248) 0px 0px 0px 4px inset', 'rgb(10, 10, 15) 0px 0px 0px 8px inset']),
    'va2': dict(bg='rgb(221, 210, 251)', color='rgb(10, 10, 15)', shadow=['rgb(43, 38, 69) 0px 0px 0px 4px inset']),
    'va3': dict(bg='rgb(244, 243, 248)', color='rgb(77, 63, 158)', shadow=['rgb(77, 63, 158) 0px 0px 0px 4px inset']),
}
LAB_QUERIES = ['i3=1', 'i3=2', 'i3=3', 'i3=cmp']

HERE = os.path.dirname(os.path.abspath(__file__))
SCREENS = os.path.join(HERE, '..', 'docs', 'design', 'design', 'screens')
LAB_DEFAULT = os.path.join(HERE, '..', 'local', 'archive', 'design-system-v2', 'lab', 'focus.html')


def main():
    only = None
    for a in sys.argv[1:]:
        if a.startswith('--only'):
            only = a.split('=', 1)[1].split(',') if '=' in a else sys.argv[sys.argv.index(a) + 1].split(',')
    strict_cards = '--cards' in sys.argv
    ff = FF()
    labarg = [a for a in sys.argv if a.startswith('--lab')]
    if labarg:
        labpath = os.path.abspath(labarg[0].split('=', 1)[1] if '=' in labarg[0] else LAB_DEFAULT)
        try:
            tot = 0; bad = []
            for q in LAB_QUERIES:
                ff.get('file://' + labpath + '?' + q); time.sleep(1)
                r = ff.js(COLOR_JS, ['lab', LAB_EXPECT]); tot += r['n']; bad += [(q,) + tuple(x) for x in r['R']]
        finally:
            ff.close()
        print('лаборатория: проверено цветов фокуса %d (по сценам %s)' % (tot, ', '.join(LAB_QUERIES)))
        for b in bad: print('РАСХОЖДЕНИЕ %s: %s %s — %s' % b)
        print('расхождений цвета: %d' % len(bad)); return 1 if bad else 0
    bad = {}
    cards = {}
    total_focus = total_cards = total_k2 = total_color = 0
    colorbad = {}
    mink2 = minn = minh = 99
    files = sorted(glob.glob(os.path.join(SCREENS, '*.html')))
    try:
        for p in files:
            n = os.path.basename(p)[:-5]
            if n.startswith('phone-') or n == 'index' or (only and n not in only):
                continue
            ff.get('file://' + os.path.abspath(p))
            r = ff.js(JS)
            cr = ff.js(COLOR_JS, ['screen', SCREEN_EXPECT]); total_color += cr['n']
            for kind, el, info in cr['R']: colorbad.setdefault(n, []).append((kind, el, info))
            total_focus += r['nFocus']; total_cards += r['nCards']; total_k2 += r['nK2']; minh = min(minh, r['minH']); mink2 = min(mink2, r['minK2']); minn = min(minn, r['minN'])
            for kind, el, info in r['R']:
                (cards if kind.startswith('card-') else bad).setdefault(n, []).append((kind, el, info))
    finally:
        ff.close()
    print('макетов проверено: %d; подложек (с кантом в фокусе и кнопок-пилюль, любое состояние): %d; карточек с подложкой: %d; постеров K2 в фокусе: %d (мин. зазор до подписи %.1f dp, до соседа %.1f dp, до заголовка ряда %.1f dp)' % (len([f for f in files if not os.path.basename(f).startswith('phone-')]), total_focus, total_cards, total_k2, mink2, minn, minh))
    for n, l in sorted(bad.items()):
        for k, e, i in l[:6]:
            print('НАРУШЕНИЕ %s: %s %s — %s' % (n, k, e, i))
    for n, l in sorted(colorbad.items()):
        for k, e, i in l[:(99 if '--all' in sys.argv else 6)]:
            print('РАСХОЖДЕНИЕ ЦВЕТА %s: %s %s — %s' % (n, k, e, i))
    print('цвет фокуса: проверено подложек с кантом 2 dp: %d; расхождений заявленного и вычисленного: %d' % (total_color, sum(len(v) for v in colorbad.values())))
    ncard = sum(len(v) for v in cards.values())
    print('нарушений: %d; подпись карточек у края подложки (ждёт выбора варианта карточки): %d в %d макетах' % (sum(len(v) for v in bad.values()), ncard, len(cards)))
    return 1 if bad or colorbad or (strict_cards and cards) else 0


if __name__ == '__main__':
    sys.exit(main())
