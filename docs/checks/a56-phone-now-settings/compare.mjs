// Element boxes of the app (390 × 844 pt) against the phone mockups (780 × 1688 px = pt × 2).
// Run after the mock dev server is up (see shoot.mjs); writes compare.md and compare-<screen>.png.
import { writeFileSync, readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { launch, sleep } from './browser.mjs';

const BASE = process.env.BASE || 'http://127.0.0.1:5198';
const here = name => fileURLToPath(new URL(name, import.meta.url));
const mockup = name => pathToFileURL(here(`../../design/design/screens/phone-${name}.html`)).href;
const TOLERANCE = 4;
const browser = await launch();

// Mockups are plain inline-styled HTML: elements are found by their text or a style fragment.
const helpers = `
  const all = () => [...document.querySelectorAll('body *')];
  window.T = (text, up = 0) => { let e = all().find(e => e.textContent.trim() === text && ![...e.children].some(c => c.textContent.trim() === text)); while (up--) e = e.parentElement; return e; };
  window.S = (style, i = 0) => all().filter(e => (e.getAttribute('style') || '').includes(style))[i];
  window.$ = (s, i = 0) => document.querySelectorAll(s)[i];
  window.TX = (s, text) => [...document.querySelectorAll(s)].find(e => e.textContent.includes(text));
`;
const fillValue = (selector, value) => `(() => { const e = document.querySelector(${JSON.stringify(selector)}); e.focus(); e.value = ${JSON.stringify(value)}; e.dispatchEvent(new Event('input', { bubbles: true })); })()`;
/** [label, mockup expression, app expression, sides to compare] */
const screens = [
  { name: 'now', scenario: 'series', path: '/now', ready: '.player', items: [
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['кадр', `S('height:394px')`, `$('.frame')`, 'xywh'],
    ['название', `T('Одни из нас')`, `$('.now-title h2')`, 'xyh'],
    ['серия', `T('С1 Э3 · Долго, долго')`, `$('.now-title p')`, 'xyh'],
    ['полоса', `S('height:12px')`, `$('.seek-bar')`, 'xywh'],
    ['времена', `T('29:04', 1)`, `$('.seek-times')`, 'xywh'],
    ['−10', `S('width:104px; height:104px', 0)`, `$('.round-control', 0)`, 'xywh'],
    ['пауза', `S('width:152px')`, `$('.round-control.main')`, 'xywh'],
    ['+10', `S('width:104px; height:104px', 1)`, `$('.round-control', 2)`, 'xywh'],
    ['следующая', `S('width:104px; height:104px', 2)`, `$('.round-control', 3)`, 'xywh'],
    ['«Звук»', `S('height:104px; border-radius:20px', 0)`, `$('.track', 0)`, 'xywh'],
    ['«Субтитры»', `S('height:104px; border-radius:20px', 1)`, `$('.track', 1)`, 'xywh'],
    ['статистика', `T('Буфер 42 с', 1)`, `$('.stats')`, 'xyh'],
    ['«Остановить»', `$('button')`, `$('.stop')`, 'xywh'],
    ['нижняя панель', `$('nav')`, `$('.tabs')`, 'xywh'],
  ] },
  { name: 'mine', path: '/mine', ready: '.row', items: [
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['«Продолжить просмотр»', `$('h2')`, `$('.continue h2')`, 'xyh'],
    ['карточка 1, кадр', `S('height:226px', 0)`, `$('.continue-art', 0)`, 'xywh'],
    ['карточка 2, кадр', `S('height:226px', 1)`, `$('.continue-art', 1)`, 'xywh'],
    ['pill «Новая серия»', `T('Новая серия')`, `$('.pill')`, 'xywh'],
    ['название карточки', `T('Одни из нас')`, `$('.continue-title')`, 'xyh'],
    ['строка карточки', `T('С2 Э1 · вышла 3 дня назад')`, `$('.continue-line')`, 'xyh'],
    ['чип «Избранное»', `T('Избранное')`, `$('.mine-chips .chip', 0)`, 'xywh'],
    ['чип «История»', `T('История')`, `$('.mine-chips .chip', 1)`, 'xywh'],
    ['постер 1', `S('width:96px; height:144px', 0)`, `$('.row-poster', 0)`, 'xywh'],
    ['название 1', `T('Дюна: Часть вторая')`, `$('.row-title', 0)`, 'xyh'],
    ['подпись 1', `T('Фильм · 2024 · добавлено 18 ноября')`, `$('.row-caption', 0)`, 'xyh'],
    ['шеврон 1', `$('section svg')`, `$('.row-chevron')`, 'xywh'],
    ['постер 4', `S('width:96px; height:144px', 3)`, `$('.row-poster', 3)`, 'xywh'],
  ] },
  { name: 'profile', path: '/mine', ready: '.row', prepare: async p => {
    await p.click('.profile'); await p.clickText('.profile-row', 'Аня'); await p.see('.pin input'); await p.evaluate(fillValue('.pin input', '12')); await sleep(200);
  }, items: [
    ['лист', `$('[role=dialog]')`, `$('.profile-sheet')`, 'xywh'],
    ['ручка', `$('[role=dialog] > span')`, `$('.profile-sheet .sheet-handle')`, 'xywh'],
    ['заголовок', `$('[role=dialog] h2')`, `$('.profile-sheet h2')`, 'xyh'],
    ['пояснение', `$('[role=dialog] p')`, `$('.profile-sheet .panel-text')`, 'xyh'],
    ['строка 1', `$('[role=dialog] > div', 0)`, `$('.profiles li', 0)`, 'xywh'],
    ['аватар 1', `S('width:80px; height:80px', 0)`, `$('.profile-sheet .avatar', 0)`, 'xywh'],
    ['строка 2 (выбранная)', `$('[role=dialog] > div', 1)`, `$('.profiles li', 1)`, 'xywh'],
    ['«ПИН профиля»', `T('ПИН профиля «Аня»')`, `$('.pin > span')`, 'xyh'],
    ['ячейка 1', `S('width:96px; height:112px', 0)`, `$('.pin-cell', 0)`, 'xywh'],
    ['ячейка 4', `S('width:96px; height:112px', 3)`, `$('.pin-cell', 3)`, 'xywh'],
    ['строка 3', `$('[role=dialog] > div', 2)`, `$('.profiles li', 2)`, 'xywh'],
    ['«Отмена»', `$('[role=dialog] button', 0)`, `$('.profile-sheet .panel-actions button', 0)`, 'xywh'],
    ['«Переключить»', `$('[role=dialog] button', 1)`, `$('.profile-sheet .panel-actions button', 1)`, 'xywh'],
  ] },
  { name: 'settings', path: '/settings', ready: '.section-text small.warning', items: [
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['строка «Профили»', `T('Профили', 2)`, `$('.section-row', 0)`, 'xywh'],
    ['значок', `$('section svg')`, `$('.section-icon')`, 'xywh'],
    ['название', `T('Профили')`, `$('.section-text > span')`, 'xyh'],
    ['подпись', `T('3 · на ТВ сейчас Профиль 1')`, `$('.section-text small')`, 'xyh'],
    ['строка 2', `T('Поиск раздач', 2)`, `$('.section-row', 1)`, 'xywh'],
    ['строка 4', `T('Воспроизведение', 2)`, `$('.section-row', 3)`, 'xywh'],
    ['строка 7', `T('Интерфейс', 2)`, `$('.section-row', 6)`, 'xywh'],
    ['шеврон', `$('section svg', 1)`, `$('.section-chevron')`, 'xywh'],
  ] },
  { name: 'settings-torrserver', path: '/settings/TORRSERVER', ready: '.settings-form', prepare: async p => {
    await p.clickText('.form-actions button', 'Проверить'); await p.text('требует пароль');
    await p.evaluate(fillValue('[id="setting-torrserver.password"]', 'x'.repeat(18))); await sleep(200);
  }, items: [
    ['«Назад»', `S('transform:rotate(90deg)')`, `$('.back')`, 'xywh'],
    ['заголовок', `$('h1')`, `$('.top h1')`, 'xyh'],
    ['подпись «Адрес»', `T('Адрес')`, `$('.setting label', 0)`, 'xyh'],
    ['поле адреса', `S('height:104px; border-radius:20px', 0)`, `$('.setting .input', 0)`, 'xywh'],
    ['поле логина', `S('height:104px; border-radius:20px', 1)`, `$('.setting .input', 1)`, 'xywh'],
    ['поле пароля', `S('height:104px; border-radius:20px', 2)`, `$('.setting .input', 2)`, 'xywh'],
    ['подпись о секрете', `T('Пароль сохранится на телевизоре. Обратно на телефон он не передаётся.')`, `$('.setting-secret .field-caption')`, 'xyh'],
    ['блок результата', `T('Сервер отвечает, но требует пароль.', 1)`, `$('.result')`, 'xywh'],
    ['«Сохранить»', `$('section button', 0)`, `$('.form-actions button', 0)`, 'xywh'],
    ['«Проверить»', `$('section button', 1)`, `$('.form-actions button', 1)`, 'xywh'],
  ] },
];

const box = (page, expression, scale) => page.evaluate(`(() => { const e = ${expression}; if (!e) return null; const r = e.getBoundingClientRect(); return { x: r.x / ${scale}, y: r.y / ${scale}, w: r.width / ${scale}, h: r.height / ${scale} }; })()`);
const rows = [];
let worst = 0, outside = 0;
for (const screen of screens) {
  await fetch(`${BASE}/__mock/scenario?name=${screen.scenario ?? 'demo'}`);
  const source = await browser.page({ width: 780, height: 1688, scale: 0.5 });
  await source.goto(mockup(screen.name));
  await source.see('body > div'); await sleep(200);
  await source.evaluate(helpers);
  const app = await browser.page({ safeTop: 44, scale: 1 });
  await app.goto(BASE + screen.path);
  await app.see(screen.ready); await sleep(500);
  if (screen.prepare) await screen.prepare(app);
  await app.evaluate(helpers); await sleep(200);
  for (const [label, from, to, sides] of screen.items) {
    const a = await box(source, from, 2), b = await box(app, to, 1);
    if (!a || !b) { rows.push([screen.name, label, '—', '—', a ? 'нет в приложении' : 'нет в макете']); outside++; continue; }
    const delta = Math.max(...[...sides].map(side => Math.abs(a[side] - b[side])));
    worst = Math.max(worst, delta);
    if (delta > TOLERANCE) outside++;
    const show = r => `${Math.round(r.x)}, ${Math.round(r.y)}, ${Math.round(r.w)} × ${Math.round(r.h)}`;
    rows.push([screen.name, label, show(a), show(b), `${delta.toFixed(1)}${delta > TOLERANCE ? ' ✗' : ''}`]);
  }
  const shot = here(`compare-${screen.name}-app.png`), original = here(`compare-${screen.name}-mock.png`);
  await app.evaluate(`document.activeElement?.blur?.()`);
  if (screen.name === 'profile') await app.evaluate(`document.querySelector('.pin input').focus()`);
  await app.shot(shot); await source.shot(original);
  // Side by side: mockup left, app right.
  const pair = await browser.page({ width: 800, height: 844, scale: 1 });
  const data = file => `data:image/png;base64,${readFileSync(file).toString('base64')}`;
  writeFileSync(here('.pair.html'), `<body style="margin:0;background:#ff00ff;display:flex;gap:20px"><img src="${data(original)}" width="390"><img src="${data(shot)}" width="390">`);
  await pair.goto(pathToFileURL(here('.pair.html')).href); await pair.see('img'); await sleep(200);
  await pair.shot(here(`compare-${screen.name}.png`));
}
await browser.close();
await fetch(`${BASE}/__mock/scenario?name=demo`);
const { rmSync } = await import('node:fs');
rmSync(here('.pair.html'));
for (const screen of screens) for (const kind of ['app', 'mock']) rmSync(here(`compare-${screen.name}-${kind}.png`));
const table = ['| Экран | Элемент | Макет (x, y, w × h), pt | Приложение | Δmax, pt |', '| --- | --- | --- | --- | --- |', ...rows.map(row => `| ${row.join(' | ')} |`)];
writeFileSync(here('compare.md'), `# Сравнение с макетами телефона\n\nСоздано \`compare.mjs\`; макет слева, приложение справа на \`compare-*.png\`. Допуск ±${TOLERANCE} pt.\nЭлементов: ${rows.length}, вне допуска: ${outside}, наибольшее расхождение: ${worst.toFixed(1)} pt.\n\n${table.join('\n')}\n`);
console.log(table.join('\n'));
console.log(`elements ${rows.length}, outside ${outside}, worst ${worst.toFixed(1)} pt`);
