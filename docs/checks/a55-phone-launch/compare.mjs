// Element boxes of the app (390 × 844 pt) against the phone mockups (780 × 1688 px = pt × 2).
// Run after the mock dev server is up (see shoot.mjs); writes compare.md and compare-<screen>.png.
import { writeFileSync, readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { launch, sleep } from './browser.mjs';

const BASE = process.env.BASE || 'http://127.0.0.1:5197';
const here = name => fileURLToPath(new URL(name, import.meta.url));
const mockup = name => pathToFileURL(here(`../../design/design/screens/phone-${name}.html`)).href;
const TOLERANCE = 4;
await fetch(`${BASE}/__mock/scenario?name=demo`);
const browser = await launch();

// Mockups are plain inline-styled HTML: elements are found by their text or a style fragment.
const helpers = `
  const all = () => [...document.querySelectorAll('body *')];
  window.T = (text, up = 0) => { let e = all().find(e => e.textContent.trim() === text && ![...e.children].some(c => c.textContent.trim() === text)); while (up--) e = e.parentElement; return e; };
  window.S = (style, i = 0) => all().filter(e => (e.getAttribute('style') || '').includes(style))[i];
  window.$ = (s, i = 0) => document.querySelectorAll(s)[i];
  window.TX = (s, text) => [...document.querySelectorAll(s)].find(e => e.textContent.includes(text));
`;
/** [label, mockup expression, app expression, sides to compare] */
const screens = [
  { name: 'pair', scenario: 'unpaired', path: '/', ready: '.pair', prepare: async p => { await p.type('.code input', '4729'); await sleep(200); }, items: [
    ['логотип', `$('img[alt=Plasma]')`, `$('.pair-logo')`, 'xywh'],
    ['заголовок', `$('h1')`, `$('.pair h1')`, 'xywh'],
    ['пояснение', `$('section p')`, `$('.pair-body > p')`, 'xyh'],
    ['ряд ячеек', `$('section > div')`, `$('.cells')`, 'xywh'],
    ['первая ячейка', `$('section > div > span')`, `$('.cell')`, 'xywh'],
    ['подсказка', `$('section > div', 1)`, `$('.pair-hint')`, 'xyh'],
    ['«Подключить»', `$('button')`, `$('.pair-foot .btn')`, 'xywh'],
    ['подпись о сети', `T('Работает только в домашней сети. Не используйте в публичном Wi-Fi.')`, `$('.pair-foot p')`, 'xyh'],
  ] },
  { name: 'search', path: '/search', ready: '.card-title', items: [
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['аватар', `$('[role=button] > span')`, `$('.avatar')`, 'xywh'],
    ['поле', `S('height:96px')`, `$('.field')`, 'xywh'],
    ['чип «Фильмы»', `T('Фильмы')`, `TX('.chip', 'Фильмы')`, 'xyh'],
    ['постер 1', `S('aspect-ratio:2/3')`, `$('.poster')`, 'xywh'],
    ['постер 3', `S('aspect-ratio:2/3', 2)`, `$('.poster', 2)`, 'xywh'],
    ['значок статуса', `$('[aria-label=Просмотрено]')`, `$('.badge')`, 'xywh'],
    ['название 1', `T('Интерстеллар')`, `$('.card-title')`, 'xyh'],
    ['год и оценка 1', `T('2014 · TMDB 8,4')`, `$('.card-caption')`, 'xyh'],
    ['постер 4 (2-й ряд)', `S('aspect-ratio:2/3', 3)`, `$('.poster', 3)`, 'xywh'],
    ['нижняя панель', `$('nav')`, `$('.tabs')`, 'xywh'],
    ['вкладка «Поиск», значок', `$('nav svg')`, `$('.tabs svg')`, 'ywh'],
  ] },
  { name: 'details', path: '/search/title/tmdb%3Amovie%3A7', ready: '.details .grid', items: [
    ['backdrop', `S('height:620px')`, `$('.backdrop')`, 'xywh'],
    ['«Назад»', `S('transform:rotate(90deg)')`, `$('.back')`, 'xywh'],
    ['название', `$('section h1')`, `$('.details-body h1')`, 'xyh'],
    ['метаданные', `T('Фильм · Приключения · 2 ч 53 мин · 2026')`, `$('.meta')`, 'xyh'],
    ['рейтинг IMDb', `$('[aria-label="IMDb 8.2"]')`, `$('.rating.imdb')`, 'xyh'],
    ['статус просмотра', `T('Ещё 1 ч 41 мин')`, `$('.watch-line')`, 'xyh'],
    ['«Продолжить на ТВ»', `$('section button')`, `$('.btn.primary')`, 'xywh'],
    ['«Выбрать раздачу»', `$('section button', 1)`, `$('.btn.grow')`, 'xywh'],
    ['избранное', `$('section button', 2)`, `$('.btn.round')`, 'xywh'],
    ['подпись автовыбора', `T('Раздача подберётся сама: 1080p · Дубляж · LostFilm')`, `$('.note')`, 'xyh'],
    ['описание', `$('section p')`, `$('.overview')`, 'xyh'],
    ['«Похожие»', `$('section h2')`, `$('.details-body h2')`, 'xyh'],
    ['постер «Похожих»', `S('aspect-ratio:2/3')`, `$('.details .poster')`, 'xywh'],
  ] },
  { name: 'releases', path: '/search/title/tmdb%3Amovie%3A7/releases', ready: '.release', prepare: async p => {
    for (const [chip, value] of [['Качество', '1080p'], ['Озвучка', 'Дубляж']]) { await p.clickText('.release-chips button', chip); await p.clickText('.sheet-row', value); await p.waitFor(`!document.querySelector('.sheet')`); }
    await p.waitFor(`document.querySelector('.chip.source').textContent.includes('jac.red')`);
    await p.evaluate(`document.activeElement?.blur()`);
  }, items: [
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['подзаголовок', `T('Одиссея · 2026 · 37 раздач · jac.red')`, `$('.subtitle')`, 'xyh'],
    ['чип источника', `T('Авто · jac.red')`, `$('.chip.source')`, 'xywh'],
    ['чип качества', `T('1080p')`, `TX('button.chip', '1080p')`, 'xywh'],
    // The mockup pushes the list down with the A22 fallback banner: only the box itself is compared.
    ['карточка 1 (без баннера A22)', `T('Одиссея / The Odyssey (IMAX) / 2026 / BDRip (1080p) | Дубляж | HDRezka', 1)`, `$('.release')`, 'xwh'],
    ['название раздачи', `T('Одиссея / The Odyssey (IMAX) / 2026 / BDRip (1080p) | Дубляж | HDRezka')`, `$('.release-title')`, 'xwh'],
    ['тег качества', `T('1080p', 0) && [...document.querySelectorAll('span')].filter(e => e.textContent === '1080p')[1]`, `$('.tag')`, 'xh'],
  ], relative: [`T('Одиссея / The Odyssey (IMAX) / 2026 / BDRip (1080p) | Дубляж | HDRezka', 1)`, `$('.release')`, [
    ['название от верха карточки', `T('Одиссея / The Odyssey (IMAX) / 2026 / BDRip (1080p) | Дубляж | HDRezka')`, `$('.release-title')`],
    ['теги от верха карточки', `T('IMAX')`, `TX('.tag', 'IMAX')`],
    ['размер от верха карточки', `T('21,96 ГБ')`, `$('.release-meta > span')`],
  ]] },
  { name: 'episodes', path: '/search/title/tmdb%3Atv%3A100/releases', ready: '.release', prepare: async p => { await p.clickText('.release', 'LostFilm'); await p.text('Долго, долго'); await p.evaluate(`document.activeElement?.blur()`); }, items: [
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['подзаголовок', `T('Одни из нас · WEB-DL 1080p · LostFilm')`, `$('.subtitle')`, 'xyh'],
    ['чип «Сезон 1»', `T('Сезон 1')`, `TX('.chip', 'Сезон 1')`, 'xyh'],
    ['кадр 1', `S('width:240px; height:136px')`, `$('.still')`, 'xywh'],
    ['название 1', `T('1. Когда ты потерян во тьме')`, `$('.episode-title')`, 'xy'],
    ['кнопка ▶ 1', `S('width:80px; height:80px')`, `$('.play')`, 'xywh'],
    ['кадр 2', `S('width:240px; height:136px', 1)`, `$('.still', 1)`, 'xywh'],
    ['кадр 6', `S('width:240px; height:136px', 5)`, `$('.still', 5)`, 'xywh'],
  ] },
];

const rect = (page, expression, divide) => page.evaluate(`(() => { const e = ${expression}; if (!e) return null; const r = e.getBoundingClientRect(); return { x: r.x / ${divide}, y: r.y / ${divide}, w: r.width / ${divide}, h: r.height / ${divide} }; })()`);
const lines = ['| Экран | Элемент | Макет x, y, w, h (pt) | Приложение | Δ по сверяемым сторонам | ±4 pt |', '| --- | --- | --- | --- | --- | --- |'];
const show = r => r ? [r.x, r.y, r.w, r.h].map(v => +v.toFixed(1)).join(', ') : 'нет';
let outside = 0, total = 0;
try {
  for (const screen of screens) {
    await fetch(`${BASE}/__mock/scenario?name=${screen.scenario ?? 'demo'}`);
    const design = await browser.page({ width: 780, height: 1688, scale: 1 });
    await design.send('Emulation.setDeviceMetricsOverride', { width: 780, height: 1688, deviceScaleFactor: 1, mobile: false });
    await design.goto(mockup(screen.name)); await design.waitFor(`document.readyState === 'complete'`);
    await design.evaluate(`${helpers}; document.fonts.ready.then(() => true)`);
    const app = await browser.page({ safeTop: 44 });
    await app.goto(BASE + screen.path); await app.see(screen.ready);
    await screen.prepare?.(app);
    await app.evaluate(`${helpers}; window.scrollTo(0, 0); document.fonts.ready.then(() => true)`); await sleep(400);
    const add = (label, a, b, sides) => {
      total++;
      const delta = a && b ? [...sides].map(side => [side, +(b[side] - a[side]).toFixed(1)]) : null;
      const ok = delta && delta.every(([, d]) => Math.abs(d) <= TOLERANCE);
      if (!ok) outside++;
      lines.push(`| ${screen.name} | ${label} | ${show(a)} | ${show(b)} | ${delta ? delta.map(([s, d]) => `${s} ${d > 0 ? '+' : ''}${d}`).join(', ') : '—'} | ${ok ? 'да' : '**нет**'} |`);
    };
    for (const [label, a, b, sides] of screen.items) add(label, await rect(design, a, 2), await rect(app, b, 1), sides);
    if (screen.relative) {
      const [boxA, boxB, items] = screen.relative;
      const a0 = await rect(design, boxA, 2), b0 = await rect(app, boxB, 1);
      for (const [label, a, b] of items) {
        const ra = await rect(design, a, 2), rb = await rect(app, b, 1);
        add(label, ra && { ...ra, y: ra.y - a0.y }, rb && { ...rb, y: rb.y - b0.y }, 'y');
      }
    }
    // Side by side for the eye: mockup left, app right.
    const shotA = here(`.mockup.png`), shotB = here(`.app.png`);
    await design.shot(shotA); await app.shot(shotB);
    const pair = await browser.page({ width: 800, height: 844, scale: 1.5 });
    await pair.send('Emulation.setDeviceMetricsOverride', { width: 800, height: 844, deviceScaleFactor: 1.5, mobile: false });
    const data = file => `data:image/png;base64,${readFileSync(file).toString('base64')}`;
    await pair.evaluate(`document.body.style.cssText = 'margin:0;display:flex;gap:20px;background:#f0f'; document.body.innerHTML = ${JSON.stringify(`<img src="${data(shotA)}" style="width:390px;height:844px"><img src="${data(shotB)}" style="width:390px;height:844px">`)}; true`);
    await pair.shot(here(`compare-${screen.name}.png`));
  }
} finally {
  await fetch(`${BASE}/__mock/scenario?name=demo`).catch(() => {});
  await browser.close();
  const { rmSync } = await import('node:fs');
  rmSync(here('.mockup.png'), { force: true }); rmSync(here('.app.png'), { force: true });
}
writeFileSync(here('compare.md'), `# Сверка с макетами\n\nДата: ${new Date().toISOString().slice(0, 10)}. Приложение: 390 × 844 pt, DPR 2, статусная полоса макета имитирована \`--safe-top: 44px\`. Элементов: ${total}, вне допуска: ${outside}.\n\n${lines.join('\n')}\n`);
console.log(lines.join('\n'));
console.log('total', total, 'outside', outside);
