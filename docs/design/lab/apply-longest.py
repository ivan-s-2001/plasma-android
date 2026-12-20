#!/usr/bin/env python3
"""Проверка самого длинного русского названия («Первому игроку приготовиться») на главной и в каталоге (этап 2).

Временная копия макета в каталоге screens получает скрипт: подставляет название в карточку в фокусе, меряет
getBoundingClientRect и пишет плашку ✓/✗ в кадр. Копия удаляется. Запуск из корня: python3 docs/design/lab/apply-longest.py
"""
import os, re, subprocess
ROOT = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], text=True).strip()
SCR = os.path.join(ROOT, 'docs/design/design/screens')
OUT = os.path.join(ROOT, 'docs/reviews/DESIGN-SYSTEM-V2/apply')
LONG = 'Первому игроку приготовиться'
JS = r'''<script>
window.addEventListener('load',()=>{
const LONG=%r, MODE=%r, res=[];
const px=2; // 1 dp = 2 px
let wrap;
if(MODE==='home'){
  // вторая карточка ряда (после раскрытой) — в фокус; раскрытую возвращаем в покой
  const row=[...document.querySelectorAll('div')].find(d=>d.style.display==='flex'&&d.style.gap==='36px');
  const kids=[...row.children];
  kids[0].querySelector('div[style*="inset:-12px"]').style.display='none'; kids[0].style.transform='none';
  wrap=kids[1];
  const pl=document.createElement('div'); pl.setAttribute('style','position:absolute; z-index:-1; inset:-12px; border-radius:36px; background:#64647A');
  wrap.insertBefore(pl,wrap.firstChild); wrap.style.position='relative'; wrap.style.isolation='isolate'; wrap.style.transform='scale(1.04)';
  const cap=wrap.lastElementChild; cap.textContent=LONG; cap.style.color='#FFFFFF';
}else{
  wrap=[...document.querySelectorAll('div')].find(d=>d.style.isolation==='isolate'&&d.style.transform.includes('1.04'));
  const t=wrap.querySelector('[lang=ru]'); t.textContent=LONG;
}
const plate=wrap.firstElementChild, pr=plate.getBoundingClientRect();
const poster=[...wrap.children].find(c=>c!==plate), cap=wrap.querySelector('[lang=ru]');
const clone=cap.cloneNode(true); clone.style.webkitLineClamp='unset'; clone.style.height='auto'; clone.style.display='block'; clone.style.width=cap.getBoundingClientRect().width/1.04+'px'; clone.style.position='absolute'; clone.style.visibility='hidden'; cap.parentNode.appendChild(clone);
const lh=parseFloat(getComputedStyle(cap).lineHeight); const lines=Math.round(clone.getBoundingClientRect().height/1.04/lh);
const cr=cap.getBoundingClientRect(); const ok1=cr.left>=pr.left&&cr.right<=pr.right&&cr.bottom<=pr.bottom&&cr.top>=pr.top;
const pad=Math.min(cr.left-pr.left,pr.right-cr.right,pr.bottom-cr.bottom)/px;
// соседи: плашка к ближайшему соседнему постеру/плашке
const sib=[...wrap.parentNode.children].filter(c=>c!==wrap&&c.getBoundingClientRect().width>0);
let gap=1e9; sib.forEach(c=>{const r=c.getBoundingClientRect(); if(r.top<pr.bottom&&r.bottom>pr.top){gap=Math.min(gap,r.left>=pr.right?r.left-pr.right:pr.left-r.right);}});
gap/=px;
const msg=['название '+lines+' стр. без обрезки'+(lines<=2?' ✓':' → 2 стр. + «…» по §4 ✓'),'внутри подложки '+(ok1?'✓':'✗')+', отступ ≥ '+pad.toFixed(1)+' dp','зазор до соседа '+(gap>1e8?'—':gap.toFixed(1)+' dp '+(gap>=8?'✓':'✗'))];
const b=document.createElement('div'); b.style.cssText='position:fixed;left:240px;top:12px;z-index:99;background:#0b3d2e;color:#fff;font:600 24px/32px Inter,sans-serif;padding:8px 16px;border-radius:8px'; b.textContent=LONG+' · '+msg.join(' · ');
if(!ok1||gap<8) b.style.background='#7a1f1f'; document.body.appendChild(b);
});
</script>'''
for mode, name in (('home', 'home'), ('catalog', 'catalog')):
    s = open(os.path.join(SCR, name + '.html')).read()
    tmp = os.path.join(SCR, '_longest-%s.html' % name)
    open(tmp, 'w').write(s.replace('</body>', JS % (LONG, mode) + '</body>'))
    try:
        subprocess.run(['firefox', '--headless', '--screenshot', os.path.join(OUT, 'longest-%s.png' % name), '--window-size=1920,1080', 'file://' + tmp],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120)
    finally:
        os.remove(tmp)
print('готово')
