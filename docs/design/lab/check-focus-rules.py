#!/usr/bin/env python3
"""Проверка правила итерации 3 (DESIGN-SYSTEM-V2) по макетам docs/design/design/screens/*.html.

Правило: фокус не выходит за габарит элемента в покое; текст в подложке держит отступ от края
≥ радиус скругления по горизонтали и ≥ 4 dp по вертикали. Проверяется по реальной раскладке Firefox
(Marionette, без selenium): внешние тени и outline, transform: scale у всего, кроме карточек постера,
отступы текста у подложек с inset-кантом (кнопки, строки, чипы) и у подложек карточек.
Круглые кнопки (радиус = полуразмер): горизонтальное правило невыполнимо, проверяются углы значка (svg) внутри круга с запасом 4 dp; глифы «+»/«−» без svg не проверяются (рамка строки текста шире глифа).
Итерация 4 (K2): постер в фокусе с кантом — зазор до подписи и соседей ≥ 8 dp, постер внутри контейнера с overflow; scale допустим у постера с кантом.
Запуск из корня репозитория: python3 docs/design/lab/check-focus-rules.py [--only home,catalog] [--cards]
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
let nFocus=0, nCards=0, minV=99, nK2=0, minK2=99, minN=99;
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
return {R,nFocus,nCards,minV,nK2,minK2,minN};
"""

HERE = os.path.dirname(os.path.abspath(__file__))
SCREENS = os.path.join(HERE, '..', 'design', 'screens')


def main():
    only = None
    for a in sys.argv[1:]:
        if a.startswith('--only'):
            only = a.split('=', 1)[1].split(',') if '=' in a else sys.argv[sys.argv.index(a) + 1].split(',')
    strict_cards = '--cards' in sys.argv
    ff = FF()
    bad = {}
    cards = {}
    total_focus = total_cards = total_k2 = 0
    mink2 = minn = 99
    files = sorted(glob.glob(os.path.join(SCREENS, '*.html')))
    try:
        for p in files:
            n = os.path.basename(p)[:-5]
            if n.startswith('phone-') or n == 'index' or (only and n not in only):
                continue
            ff.get('file://' + os.path.abspath(p))
            r = ff.js(JS)
            total_focus += r['nFocus']; total_cards += r['nCards']; total_k2 += r['nK2']; mink2 = min(mink2, r['minK2']); minn = min(minn, r['minN'])
            for kind, el, info in r['R']:
                (cards if kind.startswith('card-') else bad).setdefault(n, []).append((kind, el, info))
    finally:
        ff.close()
    print('макетов проверено: %d; подложек (с кантом в фокусе и кнопок-пилюль, любое состояние): %d; карточек с подложкой: %d; постеров K2 в фокусе: %d (мин. зазор до подписи %.1f dp, до соседа %.1f dp)' % (len([f for f in files if not os.path.basename(f).startswith('phone-')]), total_focus, total_cards, total_k2, mink2, minn))
    for n, l in sorted(bad.items()):
        for k, e, i in l[:6]:
            print('НАРУШЕНИЕ %s: %s %s — %s' % (n, k, e, i))
    ncard = sum(len(v) for v in cards.values())
    print('нарушений: %d; подпись карточек у края подложки (ждёт выбора варианта карточки): %d в %d макетах' % (sum(len(v) for v in bad.values()), ncard, len(cards)))
    return 1 if bad or (strict_cards and cards) else 0


if __name__ == '__main__':
    sys.exit(main())
