// Screens, states and the launch path of A55 against the scenario mock.
// MOCK=1 MOCK_SCENARIO=demo pnpm --dir remote-web exec vite --host 127.0.0.1 --port 5197 --strictPort
// node docs/checks/a55-phone-launch/shoot.mjs
import { writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { launch, sleep } from './browser.mjs';

const BASE = process.env.BASE || 'http://127.0.0.1:5197';
const here = name => fileURLToPath(new URL(name, import.meta.url));
const results = [];
const check = (name, ok, detail = '') => { results.push({ name, ok: !!ok, detail: String(detail) }); console.log(ok ? 'ok  ' : 'FAIL', name, detail); };
const scenario = name => fetch(`${BASE}/__mock/scenario?name=${name}`);
const film = 'tmdb%3Amovie%3A7', series = 'tmdb%3Atv%3A100';
const browser = await launch();
const consoleMessages = [];
// 44 px of status area, as drawn in the mockups.
const open = async (path, options = {}) => { const page = await browser.page({ safeTop: 44, scale: 1, ...options }); await page.goto(BASE + path); consoleMessages.push(page.messages); return page; };
const path = page => page.evaluate('location.pathname');
const shot = (page, name) => page.shot(here(`${name}.png`));
/** Horizontal overflow of the page itself and elements poking out of the viewport. */
const overflow = page => page.evaluate(`(() => { const wide = document.documentElement.scrollWidth - innerWidth; const out = [...document.querySelectorAll('main *')].filter(e => !e.closest('.chips') && e.getBoundingClientRect().right > innerWidth + .5).map(e => e.className.baseVal ?? e.className); return { wide, out: out.slice(0, 5) }; })()`);
const fits = async (page, name) => { const o = await overflow(page); check(`${name}: nothing wider than the viewport`, o.wide <= 0 && !o.out.length, JSON.stringify(o)); };
/** Titles whose text spills sideways out of their own box: a word cut without a hyphen. */
const unbroken = async (page, name) => { const cut = await page.evaluate(`[...document.querySelectorAll('.card-title, .episode-title, .release-title, .details-body h1')].filter(e => e.scrollWidth > e.clientWidth + 1).map(e => e.textContent)`); check(`${name}: no title is cut inside a word`, !cut.length, JSON.stringify(cut)); };
/** Small touch targets: effective box including the ::after enlargement. */
const targets = page => page.evaluate(`[...document.querySelectorAll('button, a')].filter(e => e.offsetParent && !e.matches('.sheet-dim')).map(e => { const r = e.getBoundingClientRect(), a = getComputedStyle(e, '::after'); const grow = a.content !== 'none' ? { y: -parseFloat(a.top) - parseFloat(a.bottom), x: -parseFloat(a.left) - parseFloat(a.right) } : { x: 0, y: 0 }; return { c: e.className, t: e.textContent.trim().slice(0, 20), w: r.width + grow.x, h: r.height + grow.y }; }).filter(r => r.h < 43.5 || r.w < 43.5)`);

try {
  // Demo: search, film card, releases, series, episodes.
  await scenario('demo');
  let page = await open('/search');
  await page.text('Интерстеллар'); await shot(page, 'search'); await fits(page, 'search');
  check('search: default is browse "for you" for movies', page.commands.some(c => c.type === 'catalog.browse' && c.args.sort === 'FOR_YOU' && c.args.type === 'movie'));
  check('commands carry the profile revision', page.commands.every(c => c.expectedProfileRevision === 1), page.commands.map(c => c.type).join());
  check('search: touch targets >= 44', !(await targets(page)).length, JSON.stringify(await targets(page)));

  // Pagination on scroll.
  await page.evaluate('window.scrollTo(0, document.body.scrollHeight)');
  await page.waitFor(`document.querySelectorAll('.grid .card').length > 18`);
  check('search: next pages load while scrolling', true, await page.evaluate(`document.querySelectorAll('.grid .card').length`));
  await page.evaluate('window.scrollTo(0, 500)'); await sleep(200);
  const before = await page.evaluate('scrollY');
  await page.evaluate(`[...document.querySelectorAll('.card')][8].click()`);
  await page.see('.details h1');
  check('details open at the top', await page.evaluate('scrollY') === 0);
  await page.evaluate('history.back()');
  await page.see('.grid .card'); await sleep(300);
  check('back restores search scroll', Math.abs(await page.evaluate('scrollY') - before) <= 1, `${before} -> ${await page.evaluate('scrollY')}`);

  // Typing: text search without genre and sort chips.
  await page.evaluate('window.scrollTo(0, 0)');
  await page.type('.field input', 'фантастика про космос');
  await page.waitFor(`!document.querySelector('.search-chips [aria-haspopup]')`);
  await page.text('Интерстеллар'); await sleep(600); await shot(page, 'search-query');
  const searches = page.commands.filter(c => c.type === 'catalog.search' && c.args.page === 1);
  check('search: typing sends one catalog.search after the pause', searches.length === 1 && searches[0].args.query === 'фантастика про космос', searches.length);

  // Sort sheet and browser back.
  await page.click('.field-clear');
  await page.see('.search-chips [aria-haspopup]');
  await page.clickText('.search-chips button', 'Для вас'); await page.see('.sheet'); await shot(page, 'search-sort-sheet');
  await page.evaluate('history.back()'); await page.waitFor(`!document.querySelector('.sheet')`);
  check('back closes the sheet and keeps the screen', await path(page) === '/search');
  await page.clickText('.search-chips button', 'Все жанры'); await page.clickText('.sheet-row', 'Драма');
  await page.waitFor(`!document.querySelector('.sheet')`); await page.waitFor(`document.querySelector('.search-chips').textContent.includes('Драма')`);
  await sleep(300);
  check('genre goes to catalog.browse', page.commands.some(c => c.type === 'catalog.browse' && c.args.genre === '18'));

  // Film card.
  page = await open(`/search/title/${film}`);
  await page.see('.details h1'); await page.see('.details .grid .card'); await shot(page, 'details'); await fits(page, 'details');
  check('details: resume label for a started film', await page.evaluate(`document.querySelector('.btn.primary').textContent.trim() === 'Продолжить на ТВ'`));
  check('details: touch targets >= 44', !(await targets(page)).length, JSON.stringify(await targets(page)));
  await page.click('.btn.round'); await page.see('.btn.round[aria-pressed=true]');
  check('favourite toggles', true);
  await page.evaluate(`(() => { const b = document.querySelector('.btn.primary'); b.click(); b.click(); })()`);
  await page.waitFor(`location.pathname === '/now'`);
  check('double tap sends one play.auto and opens "Now"', page.commands.filter(c => c.type === 'play.auto').length === 1, page.commands.filter(c => c.type === 'play.auto').length);
  await shot(page, 'now-after-launch');
  await page.evaluate('history.back()'); await page.see('.details h1');
  check('back from "Now" returns to the card', await path(page) === `/search/title/${film}`);

  // Releases.
  await page.clickText('.btn', 'Выбрать раздачу');
  await page.see('.release'); await page.waitFor(`document.querySelector('.chip.source').textContent.includes('jac.red')`);
  await shot(page, 'releases'); await fits(page, 'releases');
  await page.clickText('.release-chips button', 'Качество'); await page.clickText('.sheet-row', '1080p'); await page.waitFor(`!document.querySelector('.sheet')`);
  await page.clickText('.release-chips button', 'Озвучка'); await page.clickText('.sheet-row', 'Дубляж'); await page.waitFor(`!document.querySelector('.sheet')`);
  await sleep(200);
  check('release filters narrow the list', await page.evaluate(`document.querySelectorAll('.release').length`) === 2);
  await shot(page, 'releases-filtered');
  check('releases: touch targets >= 44', !(await targets(page)).filter(t => !t.c.includes?.('source')).length, JSON.stringify(await targets(page)));
  await page.clickText('.release', 'две части');
  await page.see('.episode');
  check('multi-file film opens the file list', (await path(page)).includes('/files/'), await path(page));
  await shot(page, 'episodes-film-files');
  await page.evaluate('history.back()'); await page.see('.release');
  check('back keeps filters and results', await page.evaluate(`document.querySelectorAll('.release').length`) === 2 && page.commands.filter(c => c.type === 'releases.search').length === 1);
  await page.clickText('.release', 'HDRezka');
  await page.waitFor(`location.pathname === '/now'`);
  const played = page.commands.filter(c => c.type === 'play.release');
  check('single-file film starts at once with its fileId', played.length === 1 && played[0].args.fileId === 'main' && played[0].args.infoHash, JSON.stringify(played[0]?.args));

  // Series.
  page = await open(`/search/title/${series}`);
  await page.see('.episode'); await shot(page, 'details-series'); await fits(page, 'details-series');
  await page.evaluate(`document.querySelector('.seasons').scrollIntoView()`); await sleep(200); await shot(page, 'details-series-episodes');
  await page.clickText('.episode', '3. Долго');
  await page.waitFor(`location.pathname === '/now'`);
  const auto = page.commands.find(c => c.type === 'play.auto');
  check('episode on the card sends play.auto with the episode', auto?.args.episode?.episode === 3 && auto.args.episode.season === 1, JSON.stringify(auto?.args));
  await page.evaluate('history.back()'); await page.see('.episode'); await page.evaluate('window.scrollTo(0, 0)');
  await page.clickText('.btn', 'Выбрать раздачу'); await page.see('.release'); await shot(page, 'releases-series');
  await page.clickText('.release', 'LostFilm');
  await page.see('.episode'); await page.text('Долго, долго'); await shot(page, 'episodes'); await fits(page, 'episodes');
  check('series release opens episodes without launching', page.commands.filter(c => c.type === 'play.release').length === 0);
  check('episodes: subtitle names title, picture and voice', await page.evaluate(`document.querySelector('.subtitle').textContent`) === 'Одни из нас · WEB-DL 1080p · LostFilm', await page.evaluate(`document.querySelector('.subtitle').textContent`));
  await page.clickText('.chip', 'Сезон 2'); await page.text('Грядущее');
  await page.clickText('.chip', 'Сезон 1'); await page.text('Долго, долго');
  await page.clickText('.episode', '4. Пожалуйста');
  await page.waitFor(`location.pathname === '/now'`);
  const release = page.commands.find(c => c.type === 'play.release');
  check('episode in release sends play.release with fileId and episode', release?.args.fileId === 's1-4' && release.args.episode.episode === 4, JSON.stringify(release?.args));

  // Reload keeps the deep link working.
  page = await open(`/search/title/${series}/files/builtin.jac.red/show-web`);
  await page.see('.episode'); check('deep link to a file list survives reload', true);

  page = await open(`/search/title/${film}/releases`); await page.see('.release'); await page.click('.back'); await page.see('.details h1');
  check('in-app "Back" on a directly opened list goes to its card', await path(page) === `/search/title/${film}`);

  // Long Russian titles, no artwork.
  await scenario('long');
  page = await open('/search'); await page.text('Достопримечательности'); await shot(page, 'long-search'); await fits(page, 'long-search'); await unbroken(page, 'long-search');
  page = await open('/search/title/tmdb%3Amovie%3A202'); await page.see('.details h1'); await page.see('.details .grid'); await shot(page, 'long-details'); await fits(page, 'long-details'); await unbroken(page, 'long-details');
  await page.clickText('.btn', 'Выбрать раздачу'); await page.see('.release'); await shot(page, 'long-releases'); await fits(page, 'long-releases'); await unbroken(page, 'long-releases');
  page = await open(`/search/title/${series}/files/builtin.jac.red/show-web`); await page.text('достопримечательности'); await shot(page, 'long-episodes'); await fits(page, 'long-episodes'); await unbroken(page, 'long-episodes');
  page = await open('/search', { width: 360 }); await page.text('Достопримечательности'); await shot(page, 'long-search-360'); await fits(page, 'long-search at 360'); await unbroken(page, 'long-search at 360');

  // Empty.
  await scenario('empty');
  page = await open('/search'); await page.text('Ничего не найдено'); await shot(page, 'empty-search');
  page = await open(`/search/title/${film}/releases`); await page.text('Раздачи не найдены'); await shot(page, 'empty-releases');
  page = await open(`/search/title/${series}/files/builtin.jac.red/show-web`); await page.text('нет видеофайлов'); await shot(page, 'empty-episodes');

  // Errors.
  await scenario('error');
  page = await open('/search'); await page.text('TMDB не отвечает'); await shot(page, 'error-search');
  page = await open(`/search/title/${film}/releases`); await page.text('jac.red не отвечает'); await shot(page, 'error-releases');
  page = await open(`/search/title/${series}/files/builtin.jac.red/show-web`); await page.text('Метаданные раздачи не получены'); await shot(page, 'error-episodes');
  page = await open(`/search/title/${film}`); await page.see('.btn.primary'); await page.click('.btn.primary'); await page.see('.toast'); await shot(page, 'error-launch-toast');
  check('launch error stays on the card and frees the button', await path(page) === `/search/title/${film}` && await page.evaluate(`!document.querySelector('.btn.primary').disabled`));

  // Slow operations.
  await scenario('slow');
  page = await open(`/search/title/${film}/releases`); await page.waitFor(`document.querySelector('.busy-bar')`, 20_000); await shot(page, 'slow-releases');
  await page.click('.back'); await page.see('.details h1');
  await page.clickText('.btn', 'Выбрать раздачу'); await page.see('.release', 25_000);
  check('leaving a running search does not restart or break it', page.commands.filter(c => c.type === 'releases.search').length === 1);
  await page.waitFor(`document.querySelector('.release')`, 25_000);
  await page.clickText('.release', 'HDRezka'); await page.see('.release[aria-busy=true]'); await shot(page, 'slow-release-files');
  await page.click('.back'); await page.see('.details h1'); await sleep(5_000);
  check('leaving while files are read sends no play.release', !page.commands.some(c => c.type === 'play.release') && await path(page) === `/search/title/${film}`, await path(page));

  // No internet: artwork turns into placeholders. Then the TV disappears.
  await scenario('demo');
  page = await browser.page({ safeTop: 44, scale: 1 }); consoleMessages.push(page.messages);
  await page.send('Network.setBlockedURLs', { urls: ['*__mock/art*'] });
  await page.goto(`${BASE}/search`); await page.text('Интерстеллар'); await page.waitFor(`!document.querySelector('.art img')`);
  check('blocked artwork leaves placeholders, no broken images', await page.evaluate(`document.querySelectorAll('.art-empty').length > 0`));
  await scenario('offline'); await page.text('Нет связи с ТВ'); await shot(page, 'offline-search');
  check('offline keeps the data on screen', await page.evaluate(`document.querySelectorAll('.grid .card').length >= 9`));
  await page.evaluate(`document.querySelector('.card').click()`); await page.see('.state.error'); await shot(page, 'offline-details');
  check('a card opened offline explains the lost connection', await page.evaluate(`document.querySelector('.offline-note') !== null && document.body.innerText.includes('домашней сети')`));
  await scenario('demo'); await page.clickText('.btn', 'Повторить'); await page.see('.details h1');
  check('retry after reconnect opens the card', true);
  page = await open('/search'); await page.text('Интерстеллар');
  await scenario('offline');
  page = await open('/search'); await page.see('.state.error'); await shot(page, 'offline-start');
  await scenario('demo'); await page.text('Интерстеллар');
  check('a page opened without the TV connects by itself', true);
  await scenario('noprofile');
  page = await open('/search'); await page.text('Выберите профиль на ТВ'); await shot(page, 'no-profile');
  check('without an active profile no command is sent', page.commands.length === 0, page.commands.length);

  // Review W8/A55: the profile changes on the TV while the phone still waits for the file list.
  for (const [label, away] of [['same screen', false], ['after leaving and returning', true]]) {
    await scenario('slow');
    page = await open(`/search/title/${film}/releases`); await page.see('.release', 30_000);
    await page.clickText('.release', 'HDRezka'); await page.see('.release[aria-busy=true]'); await sleep(500);
    if (away) { await page.click('.back'); await page.see('.details h1'); await page.clickText('.btn', 'Выбрать раздачу'); await page.see('.release'); }
    await fetch(`${BASE}/__mock/profile`);
    if (!away) { await page.text('Профиль на ТВ сменился'); await shot(page, 'profile-switched-while-launching'); }
    await sleep(5_000); // Past the delayed releases.files answer.
    check(`profile switch ${label}: no play.release reaches the TV`, !page.commands.some(c => c.type === 'play.release') && await path(page) === `/search/title/${film}/releases`, page.commands.map(c => `${c.type}@${c.expectedProfileRevision}`).join());
    await page.see('.release', 30_000);
    check(`profile switch ${label}: the list is read again and the buttons are free`, await page.evaluate(`!document.querySelector('.release[aria-busy], .release:disabled')`) && page.commands.some(c => c.type === 'releases.search' && c.expectedProfileRevision === 2));
    await page.clickText('.release', 'HDRezka'); await page.waitFor(`location.pathname === '/now'`, 20_000);
    const launched = page.commands.filter(c => c.type === 'play.release');
    check(`profile switch ${label}: a new tap launches under the new revision`, launched.length === 1 && launched[0].expectedProfileRevision === 2, JSON.stringify(launched.map(c => c.expectedProfileRevision)));
  }
  // A modal sheet keeps keyboard focus.
  await scenario('demo');
  page = await open('/search'); await page.text('Интерстеллар'); await page.clickText('.search-chips button', 'Для вас'); await page.see('.sheet');
  const walk = await page.evaluate(`(async () => { const seen = []; for (const shiftKey of [false, false, false, false, false, false, true, true]) { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey, cancelable: true })); seen.push(document.activeElement.closest('.sheet') ? document.activeElement.textContent : 'OUTSIDE'); } return seen; })()`);
  check('Tab and Shift+Tab cycle inside the sheet', walk.join() === 'Для вас,Популярные,По рейтингу,Новинки,Для вас,Популярные,Для вас,Новинки', walk.join());

  // Pairing by code.
  await scenario('unpaired');
  page = await open('/'); await page.see('.pair');
  await shot(page, 'pair-empty');
  await page.type('.code input', '4729'); await page.waitFor(`document.querySelector('.cells').textContent === '4729'`); await shot(page, 'pair');
  await page.click('.pair-foot .btn'); await page.text('Введите все 6 цифр');
  await page.type('.code input', '00'); await page.click('.pair-foot .btn'); await page.text('Неверный код');
  check('wrong code clears the cells', await page.evaluate(`document.querySelector('.cells').textContent`) === '');
  await shot(page, 'pair-wrong');
  for (let attempt = 2; attempt <= 8; attempt++) {
    await page.type('.code input', '000000'); await page.click('.pair-foot .btn');
    await page.waitFor(`document.querySelector('.cells').textContent === '' && !document.querySelector('.pair-foot .btn').disabled`);
  }
  await page.text('Код обновлён на ТВ'); await shot(page, 'pair-rotated');
  check('the eighth wrong code reports a new code', true);
  await page.evaluate(`(() => { const d = new DataTransfer(); d.setData('text', 'Код: 123 456'); document.querySelector('.code input').dispatchEvent(new ClipboardEvent('paste', { clipboardData: d, bubbles: true, cancelable: true })); })()`);
  await page.waitFor(`document.querySelector('.cells').textContent === '123456'`);
  check('paste of "Код: 123 456" fills six cells', true);
  // The ninth request inside the window is rate limited, like the TV does.
  await page.click('.pair-foot .btn');
  await page.waitFor(`document.querySelector('.cells').textContent === '' && !document.querySelector('.pair-foot .btn').disabled`);
  check('RATE_LIMITED shows the new-code message', await page.evaluate(`document.querySelector('.pair-error').textContent.includes('Код обновлён на ТВ')`));
  await page.type('.code input', '123456'); await page.click('.pair-foot .btn'); await page.text('Интерстеллар');
  check('correct code connects', await page.evaluate(`!document.querySelector('.pair')`));

  // Pairing by QR.
  await scenario('unpaired');
  page = await open('/#pair=mock-token'); await page.text('Интерстеллар');
  check('QR token connects without the pairing screen and leaves no fragment', await page.evaluate('location.hash') === '' && await page.evaluate(`!document.querySelector('.pair')`));
  await scenario('unpaired');
  page = await open('/#pair=stale'); await page.text('QR-код не подошёл'); await shot(page, 'pair-qr-failed');
  check('stale QR token falls back to the code screen', await page.evaluate('location.hash') === '');

  // A real browser has no status area inside the page; also the English dictionary.
  await scenario('demo');
  page = await open(`/search/title/${film}`, { safeTop: null, width: 360, height: 740 }); await page.see('.details h1'); await shot(page, 'details-360-no-inset'); await fits(page, 'details at 360');
  page = await open(`/search/title/${film}`, { language: 'en' }); await page.text('Resume on TV'); await shot(page, 'details-en'); await fits(page, 'details en');
} catch (error) {
  check('script finished', false, error.stack);
} finally {
  await scenario('demo').catch(() => {});
  await browser.close();
  // 401, 503 and blocked artwork are provoked on purpose.
  const noise = consoleMessages.flat().filter(text => !/Failed to load resource|WebSocket connection to/.test(text));
  writeFileSync(here('results.json'), JSON.stringify({ date: new Date().toISOString(), base: BASE, passed: results.filter(r => r.ok).length, failed: results.filter(r => !r.ok).length, results, console: noise }, null, 2) + '\n');
  console.log('passed', results.filter(r => r.ok).length, 'failed', results.filter(r => !r.ok).length, 'console', noise.slice(0, 10));
  process.exitCode = results.every(r => r.ok) ? 0 : 1;
}
