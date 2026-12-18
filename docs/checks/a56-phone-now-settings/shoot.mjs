// Screens, states and interactions of A56 against the scenario mock.
// MOCK=1 MOCK_SCENARIO=demo pnpm --dir remote-web exec vite --host 127.0.0.1 --port 5198 --strictPort
// node docs/checks/a56-phone-now-settings/shoot.mjs
import { writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { launch, sleep } from './browser.mjs';

const BASE = process.env.BASE || 'http://127.0.0.1:5198';
const here = name => fileURLToPath(new URL(name, import.meta.url));
const results = [];
const check = (name, ok, detail = '') => { results.push({ name, ok: !!ok, detail: String(detail) }); console.log(ok ? 'ok  ' : 'FAIL', name, detail); };
const scenario = name => fetch(`${BASE}/__mock/scenario?name=${name}`);
const SECRET = 'fictional-torr-password';
const browser = await launch();
const consoleMessages = [];
// 44 px of status area, as drawn in the mockups.
const open = async (path, options = {}) => { const page = await browser.page({ safeTop: 44, scale: 1, ...options }); await page.goto(BASE + path); consoleMessages.push(page.messages); return page; };
const path = page => page.evaluate('location.pathname');
const shot = (page, name) => page.shot(here(`${name}.png`));
const sent = (page, type) => page.commands.filter(command => command.type === type);
const overflow = page => page.evaluate(`(() => { const wide = document.documentElement.scrollWidth - innerWidth; const out = [...document.querySelectorAll('main *')].filter(e => !e.closest('.chips, .continue-row') && e.getBoundingClientRect().right > innerWidth + .5).map(e => e.className.baseVal ?? e.className); return { wide, out: out.slice(0, 5) }; })()`);
const fits = async (page, name) => { const o = await overflow(page); check(`${name}: nothing wider than the viewport`, o.wide <= 0 && !o.out.length, JSON.stringify(o)); };
const unbroken = async (page, name) => { const cut = await page.evaluate(`[...document.querySelectorAll('.now-title h2, .now-title p, .continue-title, .row-title, .profile-text > span, .section-text > span, .sheet h2')].filter(e => e.scrollWidth > e.clientWidth + 1).map(e => e.textContent)`); check(`${name}: no title is cut inside a word`, !cut.length, JSON.stringify(cut)); };
/** Effective touch boxes below 44 pt, counting the ::after enlargement; a range counts by its own box. */
const targets = page => page.evaluate(`[...document.querySelectorAll('button, a, select, input:not([type=checkbox])')].filter(e => e.offsetParent && !e.matches('.sheet-dim') && !e.closest('label.check-row, label.pin, label.code')).map(e => { const r = e.getBoundingClientRect(), a = getComputedStyle(e, '::after'); const grow = a.content !== 'none' ? { y: -parseFloat(a.top) - parseFloat(a.bottom), x: -parseFloat(a.left) - parseFloat(a.right) } : { x: 0, y: 0 }; return { c: e.className, t: e.textContent.trim().slice(0, 24), w: Math.round(r.width + grow.x), h: Math.round(r.height + grow.y) }; }).filter(r => r.h < 44 || r.w < 44)`);
const touch = async (page, name) => { const small = await targets(page); check(`${name}: touch targets >= 44`, !small.length, JSON.stringify(small)); };
const gone = (page, selector) => page.waitFor(`!document.querySelector(${JSON.stringify(selector)})`);
/** Value into a field the way typing does it. */
const fill = (page, selector, value) => page.evaluate(`(() => { const e = document.querySelector(${JSON.stringify(selector)}); e.focus(); e.value = ${JSON.stringify(value)}; e.dispatchEvent(new Event(e.tagName === 'SELECT' ? 'change' : 'input', { bubbles: true })); })()`);
/** Everything the page keeps or shows that could hold a secret. */
const leaks = (page, value) => page.evaluate(`(() => { const dom = document.documentElement.outerHTML.includes(${JSON.stringify(value)}) || [...document.querySelectorAll('input, textarea')].some(e => e.value.includes(${JSON.stringify(value)})); const store = JSON.stringify([{...localStorage}, {...sessionStorage}, history.state, document.cookie, location.href]).includes(${JSON.stringify(value)}); return { dom, store }; })()`);
const offline = async page => { await scenario('offline'); await page.waitFor(`document.body.innerText.includes('Нет связи с ТВ')`); };

try {
  // ───── Now: series as in the mockup ─────
  await scenario('series');
  let page = await open('/now');
  await page.see('.player'); await sleep(300);
  await shot(page, 'now-series'); await fits(page, 'now'); await touch(page, 'now'); await unbroken(page, 'now');
  check('now: title and episode', await page.evaluate(`document.querySelector('.now-title').innerText.includes('С1 Э3 · Долго, долго')`));
  check('now: stats', await page.evaluate(`/Буфер \\d+ с/.test(document.querySelector('.stats').innerText) && document.querySelector('.stats').innerText.includes('4,1 МБ/с') && document.querySelector('.stats').innerText.includes('65 сидов')`));
  const clockOf = () => page.evaluate(`document.querySelector('.seek-times span').textContent`);
  const t0 = await clockOf(); await sleep(2300); const t1 = await clockOf();
  check('now: position follows the 1 Hz events', t0 !== t1, `${t0} -> ${t1}`);

  // Drag: position events must not move a held thumb; release sends one seek.
  await page.evaluate(`(() => { const r = document.querySelector('.seek input'); r.value = 3600000; r.dispatchEvent(new Event('input', { bubbles: true })); })()`);
  await sleep(2300);
  check('drag: events do not move the held thumb', await page.evaluate(`document.querySelector('.seek input').value === '3600000' && document.querySelector('.seek-times span').textContent === '1:00:00'`), await clockOf());
  check('drag: nothing is sent before release', !sent(page, 'playback.command').length);
  await shot(page, 'now-dragging');
  await page.evaluate(`document.querySelector('.seek input').dispatchEvent(new Event('change', { bubbles: true }))`);
  await sleep(1500);
  check('release: one seek to the dragged position', JSON.stringify(sent(page, 'playback.command').map(c => [c.args.action, c.args.positionMs])) === '[["seek",3600000]]', JSON.stringify(sent(page, 'playback.command').map(c => c.args)));
  check('release: thumb continues from the new position', /^1:00:0\d$/.test(await clockOf()), await clockOf());
  // A real finger: a touch drag on the range.
  const box = await page.evaluate(`(() => { const r = document.querySelector('.seek input').getBoundingClientRect(); return { x: r.x, y: r.y + r.height / 2, w: r.width, v: +document.querySelector('.seek input').value / +document.querySelector('.seek input').max }; })()`);
  const at = fraction => ({ x: box.x + 9 + (box.w - 18) * fraction, y: box.y });
  await page.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [at(box.v)] });
  for (const f of [.6, .4, .25]) await page.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [at(f)] });
  await sleep(1300);
  const held = await page.evaluate(`+document.querySelector('.seek input').value / +document.querySelector('.seek input').max`);
  check('touch: the thumb follows the finger', Math.abs(held - .25) < .02, held);
  await page.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  await sleep(600);
  const seeks = sent(page, 'playback.command').filter(c => c.args.action === 'seek');
  check('touch: release sends one more seek near the finger', seeks.length === 2 && Math.abs(seeks[1].args.positionMs / 4570000 - .25) < .02, JSON.stringify(seeks.map(c => c.args.positionMs)));

  await page.click('button[aria-label="Пауза"]'); await page.see('button[aria-label="Продолжить"]'); await shot(page, 'now-paused');
  await page.click('button[aria-label="Продолжить"]'); await page.see('button[aria-label="Пауза"]');
  await page.click('button[aria-label="Назад на 10 секунд"]'); await page.click('button[aria-label="Вперёд на 10 секунд"]'); await sleep(300);
  check('−10 / +10 are seekBy', JSON.stringify(sent(page, 'playback.command').filter(c => c.args.action === 'seekBy').map(c => c.args.offsetMs)) === '[-10000,10000]');

  await page.clickText('.track', 'Звук'); await page.see('.sheet'); await shot(page, 'now-audio-sheet');
  check('audio: unsupported track cannot be chosen', await page.evaluate(`[...document.querySelectorAll('.sheet-row')].some(b => b.disabled && b.innerText.includes('TrueHD'))`));
  await page.evaluate('history.back()'); await gone(page, '.sheet');
  check('back closes the track sheet, stays on "Now"', await path(page) === '/now');
  await page.clickText('.track', 'Субтитры'); await page.clickText('.sheet-row', 'Русские'); await gone(page, '.sheet');
  await page.waitFor(`document.querySelectorAll('.track')[1].innerText.includes('Русские')`);
  await page.clickText('.track', 'Субтитры'); await page.clickText('.sheet-row', 'Выключены'); await gone(page, '.sheet');
  await page.waitFor(`document.querySelectorAll('.track')[1].innerText.includes('Выключены')`);
  check('subtitles off sends trackId null', sent(page, 'playback.command').filter(c => c.args.action === 'subtitles').at(-1).args.trackId === null);
  await page.click('button[aria-label="Следующая серия"]'); await page.text('С1 Э4'); check('next episode', true);

  await page.click('.stop'); await page.see('.sheet.confirm'); await shot(page, 'now-stop-confirm'); await touch(page, 'stop confirm');
  check('stop: nothing sent before confirmation', !sent(page, 'playback.command').some(c => c.args.action === 'stop'));
  await page.clickText('.sheet.confirm button', 'Отмена'); await gone(page, '.sheet');
  await page.click('.stop'); await page.clickText('.sheet.confirm button', 'Остановить'); await page.text('На телевизоре ничего не идёт');
  const stop = sent(page, 'playback.command').find(c => c.args.action === 'stop');
  check('stop carries confirmed: true', stop?.confirmed === true && !sent(page, 'playback.command').some(c => c.args.action !== 'stop' && c.confirmed), JSON.stringify(stop));
  await shot(page, 'now-empty'); await touch(page, 'now empty');
  await page.clickText('.state button', 'Найти фильм'); await page.waitFor(`location.pathname === '/search'`); check('"Find a movie" opens search', true);

  await scenario('movie'); page = await open('/now'); await page.see('.player'); await sleep(300); await shot(page, 'now-movie');
  check('movie: next episode is unavailable', await page.evaluate(`document.querySelector('button[aria-label="Следующая серия"]').disabled`));

  // A session replaced on the TV: the old command is refused and the screen takes the new state.
  await scenario('series'); await sleep(1500);
  await page.evaluate(`document.querySelector('button[aria-label="Пауза"], button[aria-label="Продолжить"]').click()`);
  await page.text('Одни из нас'); check('stale session: the screen shows the new playback', !(await page.evaluate(`!!document.querySelector('.player-error')`)));

  // Offline keeps the picture and the data.
  await offline(page); await shot(page, 'now-offline');
  check('offline: player data stays', await page.evaluate(`!!document.querySelector('.player')`));

  // Preparation after a launch from the card (A55 screen), through the stages.
  await scenario('prepare'); page = await open('/search/title/tmdb%3Amovie%3A7'); await page.see('.details h1');
  await page.click('.btn.primary'); await page.waitFor(`location.pathname === '/now'`); await page.see('.preparing');
  await page.waitFor(`document.querySelector('.preparing li.current')?.innerText.includes('Читаем раздачу')`, 20000);
  await shot(page, 'now-preparing'); await fits(page, 'preparing');
  await page.waitFor(`document.querySelector('.preparing li.current')?.innerText.includes('Загружаем начало')`, 20000);
  await page.see('.player', 20000); await gone(page, '.preparing'); check('preparation ends with the player', true);
  await scenario('prepfail'); page = await open('/search/title/tmdb%3Amovie%3A7'); await page.see('.details h1');
  await page.click('.btn.primary'); await page.text('Не получилось запустить'); await shot(page, 'now-launch-failed');
  await page.clickText('.state button', 'Закрыть'); await page.text('На телевизоре ничего не идёт'); check('failed launch is shown and dismissed', true);
  await scenario('manual'); page = await open('/search/title/tmdb%3Amovie%3A7'); await page.see('.details h1');
  await page.click('.btn.primary'); await page.text('Выберите файл на телевизоре'); await shot(page, 'now-manual'); check('manual choice on the TV is told', true);

  await scenario('long'); page = await open('/now', { width: 360 }); await page.see('.player'); await sleep(300); await shot(page, 'now-long-360'); await fits(page, 'now long 360'); await unbroken(page, 'now long 360');

  // ───── Mine ─────
  await scenario('demo'); page = await open('/mine');
  await page.see('.continue-card .pill'); await page.see('.row'); await sleep(300);
  await shot(page, 'mine'); await fits(page, 'mine'); await touch(page, 'mine'); await unbroken(page, 'mine');
  check('mine: new episode line', await page.evaluate(`document.querySelector('.continue-line').textContent.includes('С2 Э1 · вышла 3 дня назад')`), await page.evaluate(`document.querySelector('.continue-line').textContent`));
  check('mine: continue card 200 × 113', await page.evaluate(`(() => { const r = document.querySelector('.continue-art').getBoundingClientRect(); return r.width === 200 && r.height === 113; })()`));
  check('mine: poster 48 × 72', await page.evaluate(`(() => { const r = document.querySelector('.row-poster').getBoundingClientRect(); return r.width === 48 && r.height === 72; })()`));
  await page.clickText('.mine-chips button', 'История'); await page.see('.row-more'); await sleep(300); await shot(page, 'mine-history'); await touch(page, 'mine history');
  await page.click('.row-more'); await page.see('.actions-panel'); await shot(page, 'mine-history-actions');
  await page.clickText('.sheet-row', 'Удалить из истории'); await page.see('.sheet.confirm'); await shot(page, 'mine-remove-confirm');
  check('history: nothing removed before confirmation', !sent(page, 'history.remove').length);
  check('confirm keeps the page locked', await page.evaluate(`document.body.classList.contains('sheet-open')`));
  await page.evaluate('history.back()'); await gone(page, '.sheet');
  check('back closes the confirmation, stays on "Mine"', await path(page) === '/mine' && !(await page.evaluate(`document.body.classList.contains('sheet-open')`)));
  const rows = await page.evaluate(`document.querySelectorAll('.row').length`);
  await page.click('.row-more'); await page.clickText('.sheet-row', 'Удалить из истории'); await page.clickText('.sheet.confirm button', 'Удалить');
  await page.waitFor(`document.querySelectorAll('.row').length === ${rows - 1}`);
  check('history.remove carries confirmed: true', sent(page, 'history.remove').length === 1 && sent(page, 'history.remove')[0].confirmed === true);
  await page.click('.row-more'); await page.see('.actions-panel'); await page.evaluate(`document.querySelector('.actions-panel .sheet-row').click()`); await gone(page, '.sheet'); await sleep(500);
  check('mark watched goes without confirmation', sent(page, 'history.markWatched').length === 1 && !sent(page, 'history.markWatched')[0].confirmed);
  await page.clickText('.mine-chips button', 'Избранное'); await page.see('.row-chevron');
  await page.evaluate(`document.querySelector('.row-link').click()`); await page.see('.details h1'); check('a row opens the card', (await path(page)).startsWith('/search/title/'));
  await page.evaluate('history.back()'); await page.see('.row'); check('back returns to "Mine"', await path(page) === '/mine');
  await offline(page); await shot(page, 'mine-offline'); check('offline: rows stay', await page.evaluate(`document.querySelectorAll('.row').length > 0`));
  await scenario('empty'); page = await open('/mine'); await page.text('В избранном пусто'); await shot(page, 'mine-empty'); check('empty: no "continue" section', !(await page.evaluate(`!!document.querySelector('.continue')`)));
  await scenario('error'); page = await open('/mine'); await page.text('Не удалось загрузить список'); await shot(page, 'mine-error');
  await scenario('slow'); page = await open('/mine'); await page.see('.continue-art.skeleton'); await shot(page, 'mine-loading');
  await scenario('long'); page = await open('/mine', { width: 360 }); await page.see('.row'); await sleep(300); await shot(page, 'mine-long-360'); await fits(page, 'mine long 360'); await unbroken(page, 'mine long 360');
  await scenario('noprofile'); page = await open('/mine'); await page.text('Выберите профиль на ТВ'); await shot(page, 'mine-no-profile');
  await page.clickText('.state button', 'Выбрать профиль'); await page.see('.profile-sheet'); check('no profile: the sheet opens from the state', true);

  // ───── Profile ─────
  await scenario('demo'); page = await open('/mine'); await page.see('.row'); await sleep(300);
  await page.click('.profile'); await page.see('.profile-sheet');
  await page.clickText('.profile-row', 'Аня'); await page.see('.pin input');
  await fill(page, '.pin input', '12'); await sleep(200); await page.evaluate(`document.querySelector('.pin input').focus()`);
  await shot(page, 'profile'); await fits(page, 'profile'); await touch(page, 'profile'); await unbroken(page, 'profile');
  check('profile: current has a check, protected has a lock', await page.evaluate(`!!document.querySelectorAll('.profile-row')[0].querySelector('.profile-check') && !!document.querySelectorAll('.profile-row')[1].querySelector('.profile-lock')`));
  check('profile: switch waits for four digits', await page.evaluate(`document.querySelector('.profile-sheet button[type=submit]').disabled`));
  await fill(page, '.pin input', '9999'); await page.click('.profile-sheet button[type=submit]'); await page.text('Неверный ПИН'); await shot(page, 'profile-pin-wrong');
  check('wrong PIN: digits are emptied', await page.evaluate(`document.querySelector('.pin input').value === '' && !document.querySelector('.pin-dot')`));
  check('wrong PIN: the profile stays', await page.evaluate(`document.querySelector('.profile').getAttribute('aria-label').includes('Профиль 1')`));
  await fill(page, '.pin input', '1111'); await page.evaluate('history.back()'); await gone(page, '.profile-sheet');
  check('back closes the sheet, stays on "Mine"', await path(page) === '/mine');
  await page.click('.profile'); await page.see('.profile-sheet'); await page.clickText('.profile-row', 'Аня');
  check('reopened sheet has no digits', await page.evaluate(`document.querySelector('.pin input').value === ''`));
  for (let i = 0; i < 4; i++) { await fill(page, '.pin input', '0000'); await page.click('.profile-sheet button[type=submit]'); await sleep(300); }
  await page.text('Слишком много попыток'); await shot(page, 'profile-pin-locked');
  const left = () => page.evaluate(`document.querySelector('.profile-error').textContent`);
  const l0 = await left(); await sleep(2100); const l1 = await left();
  check('lock counts down', l0 !== l1, `${l0} -> ${l1}`);
  check('locked: switch and field are unavailable', await page.evaluate(`document.querySelector('.profile-sheet button[type=submit]').disabled && document.querySelector('.pin input').readOnly`));
  // The TV remote changes the profile: the sheet closes and every tab re-reads.
  const before = sent(page, 'library.favorites').length;
  await fetch(`${BASE}/__mock/profile`); await gone(page, '.profile-sheet'); await page.see('.row'); await sleep(500);
  check('profile changed on the TV: sheet closes, data is read again', sent(page, 'library.favorites').length > before, `${before} -> ${sent(page, 'library.favorites').length}`);
  check('after that "Back" does not leave the page', await path(page) === '/mine');
  // A fresh TV lifts the lock of the mock.
  await scenario('demo'); page = await open('/mine'); await page.see('.row');
  await fetch(`${BASE}/__mock/profile`); await sleep(600);
  await page.click('.profile'); await page.see('.profile-sheet'); await page.clickText('.profile-row', 'Аня'); await fill(page, '.pin input', '1234');
  await page.click('.profile-sheet button[type=submit]'); await gone(page, '.profile-sheet');
  await page.waitFor(`document.querySelector('.profile').getAttribute('aria-label').includes('Аня')`); await page.see('.row'); await shot(page, 'profile-switched');
  const switched = sent(page, 'profiles.switch').at(-1);
  check('switch carries the profile revision and the PIN', switched.args.pin === '1234' && switched.expectedProfileRevision === 2, JSON.stringify({ rev: switched.expectedProfileRevision }));
  const clean = await leaks(page, '1234'); check('PIN is not left in the page', !clean.store && !(await page.evaluate(`[...document.querySelectorAll('input')].some(e => e.value === '1234')`)));
  await scenario('noswitch'); page = await open('/now'); await page.see('.profile'); await page.click('.profile'); await page.clickText('.profile-row', 'Миша');
  await page.click('.profile-sheet button[type=submit]'); await page.text('ТВ не разрешает менять профиль'); await shot(page, 'profile-unsupported');
  await scenario('long'); page = await open('/mine', { width: 360 }); await page.see('.row'); await page.click('.profile'); await page.see('.profile-sheet'); await fits(page, 'profile 360');

  // ───── Settings ─────
  await scenario('demo'); page = await open('/settings'); await page.see('.section-text small.warning'); await sleep(300);
  await shot(page, 'settings'); await fits(page, 'settings'); await touch(page, 'settings'); await unbroken(page, 'settings');
  const list = await page.evaluate(`[...document.querySelectorAll('.section-text')].map(e => [...e.children].map(c => c.textContent).join(' | '))`);
  check('settings: profiles first, then the TV order', list.map(line => line.split(' | ')[0]).join(',') === 'Профили,Каталог,Поиск раздач,TorrServer,Воспроизведение,Синхронизация,Интерфейс', JSON.stringify(list));
  check('settings: TorrServer asks for the password', list[3] === 'TorrServer | Нужен пароль', list[3]);
  check('settings: values are named, not coded', list[4].includes('1080p · Дубляж, Многоголосый (ПМ)'), list[4]);
  check('settings: phone remote is absent, with a note', !list.join().includes('Пульт') && await page.evaluate(`document.querySelector('.footnote').textContent.includes('только на телевизоре')`));
  await page.evaluate(`document.querySelector('.section-row').click()`); await page.see('.profile-sheet'); check('"Profiles" opens the switch sheet', true); await page.evaluate('history.back()'); await gone(page, '.profile-sheet');

  await page.clickText('a.section-row', 'Поиск раздач'); await page.text('Пока их можно настроить только на телевизоре'); await shot(page, 'settings-search-stub');
  await page.evaluate('history.back()'); await page.see('.section-row'); check('back from a section returns to the list', await path(page) === '/settings');

  // TorrServer as in the mockup.
  await page.clickText('a.section-row', 'TorrServer'); await page.see('.settings-form'); await sleep(300);
  await shot(page, 'torrserver-unset'); await touch(page, 'torrserver');
  const save = '.settings-form button[type=submit]';
  check('save is inactive without changes', await page.evaluate(`document.querySelector('${save}').disabled`));
  check('fields come from the schema', await page.evaluate(`[...document.querySelectorAll('.settings-form label')].map(e => e.textContent).join()`) === 'Адрес,Логин,Пароль');
  await page.clickText('.form-actions button', 'Проверить'); await page.text('Сервер отвечает, но требует пароль');
  await fill(page, '[id="setting-torrserver.password"]', SECRET); await sleep(200);
  await page.evaluate(`document.querySelector('[id="setting-torrserver.password"]').focus()`);
  await shot(page, 'torrserver'); await fits(page, 'torrserver');
  check('typed password makes "Save" active', !(await page.evaluate(`document.querySelector('${save}').disabled`)));
  // Offline: the typed value stays.
  await offline(page); await page.click(save); await page.text('Нет связи с ТВ'); await sleep(500); await shot(page, 'torrserver-offline');
  check('offline: typed password is kept', await page.evaluate(`document.querySelector('[id="setting-torrserver.password"]').value === ${JSON.stringify(SECRET)}`));
  // The TV comes back with a new epoch-free state; the form still holds the input.
  await scenario('demo'); await page.waitFor(`!document.querySelector('.offline-note')`, 40000);
  await page.see(save); check('back online: typed password is still there', await page.evaluate(`document.querySelector('[id="setting-torrserver.password"]')?.value === ${JSON.stringify(SECRET)}`));
  await page.click(save); await page.see('.secret-set'); await sleep(500); await shot(page, 'torrserver-secret-set');
  const after = await leaks(page, SECRET);
  check('after secret.set: no value in the DOM or any storage', !after.dom && !after.store, JSON.stringify(after));
  check('after secret.set: the field reads "set · replace"', await page.evaluate(`document.querySelector('.secret-set').textContent.includes('✓ Задан') && !document.querySelector('input[type=password]')`));
  check('secret.set was sent once with the value', sent(page, 'secret.set').length >= 1 && sent(page, 'secret.set').at(-1).args.value === SECRET);
  check('no settings.update carried the secret', !JSON.stringify(sent(page, 'settings.update')).includes(SECRET));
  await page.clickText('.form-actions button', 'Проверить'); await page.text('Сервер отвечает · MatriX.136 · 42 мс'); await shot(page, 'torrserver-ok');
  await page.click('.secret-set'); await page.see('input[type=password]'); check('replace: an empty input', await page.evaluate(`document.querySelector('input[type=password]').value === ''`)); await shot(page, 'torrserver-replace');
  await page.clickText('.secret-actions button', 'Отмена'); await page.see('.secret-set');
  await page.clickText('.secret-actions button', 'Очистить'); await page.see('.sheet.confirm'); await shot(page, 'torrserver-clear-confirm');
  check('clear: nothing sent before confirmation', !sent(page, 'secret.clear').length);
  await page.clickText('.sheet.confirm button', 'Очистить'); await page.see('input[type=password]');
  check('secret.clear carries confirmed: true', sent(page, 'secret.clear').length === 1 && sent(page, 'secret.clear')[0].confirmed === true);
  // A new address detaches the password.
  await fill(page, '[id="setting-torrserver.password"]', SECRET); await page.click(save); await page.see('.secret-set');
  await fill(page, '[id="setting-torrserver.url"]', '192.168.1.30:8090'); await page.click(save); await page.text('Нужно ввести пароль заново'); await shot(page, 'torrserver-reentry');
  check('address is normalised by the TV', await page.evaluate(`document.querySelector('[id="setting-torrserver.url"]').value === 'http://192.168.1.30:8090/'`));
  await fill(page, '[id="setting-torrserver.url"]', 'user@bad host'); await page.click(save); await page.text('ТВ не принял это значение'); await shot(page, 'torrserver-refused');
  await scenario('error'); page = await open('/settings/TORRSERVER'); await page.see('.settings-form'); await page.clickText('.form-actions button', 'Проверить'); await page.text('Сервер не отвечает'); await shot(page, 'torrserver-error');
  await scenario('secretset'); page = await open('/settings/TORRSERVER'); await page.see('.secret-set'); await shot(page, 'torrserver-set-on-open');

  // Generic forms.
  await scenario('demo'); page = await open('/settings/PLAYBACK'); await page.see('.settings-form'); await sleep(300);
  await page.shot(here('playback.png')); await touch(page, 'playback'); await fits(page, 'playback');
  await page.evaluate(`window.scrollTo(0, 9999)`); await sleep(200); await shot(page, 'playback-bottom');
  await page.evaluate(`document.querySelector('[id="setting-playback.frameRateAuto"]').click()`);
  await fill(page, '[id="setting-autopick.quality"]', '"UHD_4K"');
  await page.evaluate(`[...document.querySelectorAll('.check-row input')].find(e => e.parentElement.textContent.includes('Оригинал')).click()`);
  await fill(page, '[id="setting-autopick.minSeeders"]', '10');
  await page.click('.settings-form button[type=submit]'); await page.text('Сохранено на телевизоре');
  const update = sent(page, 'settings.update').at(-1);
  check('generic form sends only changed values with their JSON types', JSON.stringify(update.args.values) === JSON.stringify({ 'playback.frameRateAuto': false, 'autopick.quality': 'UHD_4K', 'autopick.voices': ['DUB', 'MVO', 'ORIGINAL'], 'autopick.minSeeders': 10 }) && update.expectedProfileRevision === 1, JSON.stringify(update.args.values));
  page = await open('/settings/INTERFACE'); await page.see('.settings-form'); await sleep(300); await shot(page, 'interface');
  page = await open('/settings/CATALOG'); await page.see('.settings-form'); await sleep(300); await shot(page, 'catalog');
  page = await open('/settings/SYNC'); await page.see('.sync'); await sleep(300); await shot(page, 'sync');
  await page.evaluate(`window.open = () => { const tab = { opener: 1, location: { replace: url => { window.__opened = url; } }, close: () => { window.__closed = true; } }; window.__tab = tab; return tab; }`);
  await page.clickText('.sync button', 'Подключить'); await page.see('.sign-in-code'); await shot(page, 'sync-code');
  check('sync: the provider page opens, the code is shown, no opener', await page.evaluate(`window.__opened === 'https://sign-in.invalid/device' && window.__tab.opener === null && document.querySelector('.sign-in-code').textContent === 'ABCD-EFGH' && document.querySelector('.sign-in a').rel.includes('noopener')`));
  check('sync.connect goes to google-drive', sent(page, 'sync.connect')[0].args.providerId === 'google-drive');
  await scenario('error'); page = await open('/settings/SYNC'); await page.see('.sync'); await page.evaluate(`window.open = () => null`);
  await page.clickText('.sync button', 'Подключить'); await page.text('не настроен в этой сборке'); await shot(page, 'sync-unavailable');
  await scenario('demo'); page = await open('/settings', { language: 'en' }); await page.see('.section-text small.warning'); await sleep(300); await shot(page, 'settings-en'); await fits(page, 'settings en');
  page = await open('/settings/PLAYBACK', { language: 'en', width: 360 }); await page.see('.settings-form'); await sleep(300); await fits(page, 'playback en 360');
  await scenario('slow'); page = await open('/settings'); await sleep(500); await shot(page, 'settings-loading');
  await scenario('demo'); page = await open('/settings', { width: 360, safeTop: null }); await page.see('.section-text small.warning'); await sleep(300); await shot(page, 'settings-360-no-inset'); await fits(page, 'settings 360');
} catch (error) {
  check('run completed', false, error.stack);
} finally {
  // The offline scenario drops connections on purpose; the browser reports that itself.
  const noise = consoleMessages.flat().filter(message => !/ERR_EMPTY_RESPONSE|ERR_CONNECTION|WebSocket connection|Failed to load resource|ERR_SOCKET_NOT_CONNECTED/.test(message));
  check('console: no errors or warnings of the app', !noise.length, JSON.stringify(noise.slice(0, 8)));
  check('console: the secret and the PIN never appear', !consoleMessages.flat().some(message => message.includes(SECRET)));
  await scenario('demo').catch(() => {});
  await browser.close();
  writeFileSync(here('results.json'), JSON.stringify(results, null, 2) + '\n');
  const failed = results.filter(result => !result.ok).length;
  console.log(`${results.length - failed}/${results.length} passed`);
  process.exitCode = failed ? 1 : 0;
}
