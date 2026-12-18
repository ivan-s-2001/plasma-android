// End to end on an emulator: headless Chrome → `adb forward` → A51 server → A52/A53 bridge → TV.
// RemotePhoneProbe must be running (see README). SERIAL=emulator-5600 node docs/checks/a56-phone-now-settings/e2e.mjs
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { launch, sleep } from './browser.mjs';

const ADB = process.env.ADB || `${process.env.HOME}/Android/Sdk/platform-tools/adb`;
const SERIAL = process.env.SERIAL || 'emulator-5600';
const BASE = process.env.BASE || 'http://127.0.0.1:8095';
const here = name => fileURLToPath(new URL(name, import.meta.url));
const adb = (args, input) => execFileSync(ADB, ['-s', SERIAL, ...args], { input, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, stdio: ['pipe', 'pipe', 'pipe'] });
const read = name => JSON.parse(adb(['exec-out', 'run-as', 'app.plasmatv.tv.debug', 'cat', `files/${name}`]));
const results = [];
const check = (name, ok, detail = '') => { results.push({ name, ok: !!ok, detail: String(detail) }); console.log(ok ? 'ok  ' : 'FAIL', name, detail); };
/** What the TV itself sees, until the condition holds. */
async function tv(name, condition, timeout = 15_000) {
  let state;
  for (const end = Date.now() + timeout; Date.now() < end; await sleep(300)) {
    try { state = read('a56-tv.json'); if (condition(state)) { check(`TV: ${name}`, true, JSON.stringify(state.playback ?? state.profile)); return state; } } catch { /* The probe rewrites the file. */ }
  }
  check(`TV: ${name}`, false, JSON.stringify(state));
  return state;
}
// Never printed: compared on the TV, searched for in the page and in logcat.
const SECRET = `a56-fictional-${randomBytes(9).toString('hex')}`;

let control;
for (let i = 0; i < 200 && !control; i++, await sleep(300)) { try { control = read('a56-control.json'); } catch { /* not listening yet */ } }
if (!control) throw new Error('RemotePhoneProbe is not serving');
adb(['shell', 'run-as app.plasmatv.tv.debug sh -c "cat > files/a56-expected"'], SECRET);

const browser = await launch();
const page = await browser.page({ safeTop: 44, scale: 1 });
// The stand has no artwork: nothing may leave for the real image service.
await page.send('Network.setBlockedURLs', { urls: ['*image.tmdb.org*'] });
const shot = name => page.shot(here(`e2e-${name}.png`));
const path = () => page.evaluate('location.pathname');
const sent = type => page.commands.filter(command => command.type === type);
const gone = selector => page.waitFor(`!document.querySelector(${JSON.stringify(selector)})`);
const fill = (selector, value) => page.evaluate(`(() => { const e = document.querySelector(${JSON.stringify(selector)}); e.focus(); e.value = ${JSON.stringify(value)}; e.dispatchEvent(new Event(e.tagName === 'SELECT' ? 'change' : 'input', { bubbles: true })); })()`);
const tab = async name => { await page.clickText('.tabs a', name); };
const range = ms => page.evaluate(`(() => { const e = document.querySelector('.seek input'); e.value = ${ms}; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); })()`);
try {
  await page.goto(BASE);
  await page.type('.code input', control.code);
  await page.click('.pair-foot .btn');
  await page.see('.tabs'); check('paired with the code of the TV over the real server', true);

  // ───── Settings from the real schema ─────
  await tab('Настройки'); await page.see('.section-text small.warning'); await sleep(500); await shot('settings');
  const list = await page.evaluate(`[...document.querySelectorAll('.section-text')].map(e => [...e.children].map(c => c.textContent).join(' | '))`);
  check('sections of the real schema, in the TV order', list.map(line => line.split(' | ')[0]).join(',') === 'Профили,Каталог,Поиск раздач,TorrServer,Воспроизведение,Синхронизация,Интерфейс', JSON.stringify(list));
  check('TorrServer needs a password', list[3] === 'TorrServer | Нужен пароль', list[3]);
  check('no raw codes in the section lines', !list.some(line => /FULL_HD|UHD_4K|\bDUB\b|\bMVO\b|ru-RU|\bANY\b/.test(line)), JSON.stringify(list));

  await page.clickText('a.section-row', 'TorrServer'); await page.see('.settings-form'); await sleep(300);
  const password = '[id="setting-torrserver.password"]';
  await fill(password, SECRET);
  await page.click('.settings-form button[type=submit]'); await page.see('.secret-set'); await sleep(600); await shot('torrserver-set');
  await tv('the password is stored and equals what the phone sent', state => state.passwordSet && state.passwordMatches);
  check('phone: the field reads "set · replace"', await page.evaluate(`document.querySelector('.secret-set').textContent === '✓ Задан · заменить' && !document.querySelector('input[type=password]')`), await page.evaluate(`document.querySelector('.secret-set').textContent`));
  const leak = () => page.evaluate(`document.documentElement.outerHTML.includes(${JSON.stringify(SECRET)}) || JSON.stringify([{...localStorage}, {...sessionStorage}, history.state, document.cookie, location.href]).includes(${JSON.stringify(SECRET)})`);
  check('phone: the value is gone from the DOM and storage', !await leak());
  await page.clickText('.form-actions button', 'Проверить'); await page.see('.result.success'); await shot('torrserver-ok'); check('real settings.test answers (reason only, no version in A53)', await page.evaluate(`document.querySelector('.result').textContent`) === 'Сервер отвечает', await page.evaluate(`document.querySelector('.result').textContent`));
  // The raw answers of the TV never carry the value.
  const answers = await page.evaluate(`Promise.all(['settings.get', 'settings.schema'].map(async type => {
    const state = await fetch('/api/state', { credentials: 'same-origin' });
    const csrf = state.headers.get('X-CSRF-Token');
    const reply = await fetch('/api/commands', { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf }, body: JSON.stringify({ id: ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c => (c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16)), type, args: {} }) });
    return (await state.text()) + (await reply.text());
  })).then(parts => parts.join(''))`);
  check('settings.get, settings.schema and the snapshot do not return the value', answers.includes('"torrserver.password"') && answers.includes('"set":true') && !answers.includes(SECRET));
  check('reco.resetAt is not offered to the phone', !answers.includes('reco.resetAt'));

  await page.evaluate('history.back()'); await page.see('.section-row'); await page.waitFor(`document.querySelectorAll('.section-text')[3].textContent.includes('Подключено')`); check('section status follows the check', true);
  await page.clickText('a.section-row', 'Воспроизведение'); await page.see('.settings-form'); await sleep(300); await shot('playback');
  const options = await page.evaluate(`[...document.querySelectorAll('[id="setting-autopick.quality"] option, [id="setting-autopick.voiceLanguage"] option, [id="setting-autopick.subtitles"] option, .check-row span')].map(e => e.textContent)`);
  check('options carry the TV names', ['Любое', '4K', '1080p', 'Дубляж', 'Многоголосый (ПМ)', 'Оригинал + субтитры', 'Русский', 'Всегда русские'].every(name => options.includes(name)), JSON.stringify(options));
  await fill('[id="setting-autopick.quality"]', '"UHD_4K"'); await page.click('.settings-form button[type=submit]'); await page.text('Сохранено на телевизоре');
  await tv('the chosen quality is saved', state => state.quality === 'UHD_4K');
  await page.evaluate('history.back()'); await page.see('.section-row'); await page.clickText('a.section-row', 'Интерфейс'); await page.see('.settings-form'); await sleep(300); await shot('interface');
  check('interface: screensaver and language are named', await page.evaluate(`(() => { const text = [...document.querySelectorAll('option')].map(e => e.textContent); return ['Выкл', 'Через 5 мин', 'Русский', 'English'].every(name => text.includes(name)); })()`));

  // ───── Film: card → release → "Now" ─────
  await page.goto(`${BASE}/search/title/tmdb%3Amovie%3A910001`); await page.see('.details h1');
  await page.click('.btn.round'); await page.see('.btn.round[aria-pressed=true]');
  await page.clickText('.actions button', 'Выбрать раздачу'); await page.see('.release', 40_000); await page.evaluate(`document.querySelector('.release').click()`);
  await page.waitFor(`location.pathname === '/now'`, 40_000); await page.see('.player', 60_000);
  let state = await tv('the film plays', value => value.playback?.media === 'tmdb:movie:910001' && value.playback.playing, 40_000);
  await sleep(1500); await shot('now-film');
  check('bridge: a launch from the phone has the name of the title', await page.evaluate(`document.querySelector('.now-title h2').textContent.replaceAll('\\u00AD', '') === 'Проба фильма'`), await page.evaluate(`document.querySelector('.now-title h2').textContent`));
  await page.click('button[aria-label="Пауза"]'); await tv('pause from the phone', value => value.playback && !value.playback.playing); await page.see('button[aria-label="Продолжить"]');
  await range(100_000); await tv('seek by the scrubber', value => Math.abs(value.playback.positionMs - 100_000) < 2_000);
  await page.click('button[aria-label="Назад на 10 секунд"]'); await tv('−10 s', value => Math.abs(value.playback.positionMs - 90_000) < 2_000);
  await page.click('button[aria-label="Вперёд на 10 секунд"]'); await tv('+10 s', value => Math.abs(value.playback.positionMs - 100_000) < 2_000);
  await page.click('button[aria-label="Продолжить"]'); await tv('play from the phone', value => value.playback.playing);
  await sleep(3_000);
  const moving = await page.evaluate(`document.querySelector('.seek-times span').textContent`);
  check('phone follows the real position events', /^1:(4|5)\d$/.test(moving), moving);
  await shot('now-film-playing');
  check('stats come from the TV', await page.evaluate(`document.querySelector('.stats').textContent.includes('Буфер')`), await page.evaluate(`document.querySelector('.stats').textContent`));
  await page.click('.stop'); await page.clickText('.sheet.confirm button', 'Остановить'); await page.text('На телевизоре ничего не идёт');
  await tv('stop from the phone closes the player', value => !value.playback);

  // ───── Series: episode title, next episode ─────
  await page.goto(`${BASE}/search/title/tmdb%3Atv%3A910002`); await page.see('.details h1');
  await page.clickText('.actions button', 'Выбрать раздачу'); await page.see('.release', 40_000); await page.evaluate(`document.querySelector('.release').click()`);
  await page.see('.episode', 60_000); await page.evaluate(`document.querySelector('.episode').click()`);
  await page.waitFor(`location.pathname === '/now'`, 40_000); await page.see('.player', 60_000);
  await tv('episode 1 plays', value => value.playback?.episode === '1x1' && value.playback.playing, 40_000);
  await page.text('С1 Э1 · Первая проба'); await shot('now-series'); check('bridge: episode title reaches the phone', true);
  check('bridge: the frame has the backdrop address', await page.evaluate(`(() => { const image = document.querySelector('.frame img'); return !image || image.src.includes('a56-series'); })()`));
  const snapshot = await page.evaluate(`fetch('/api/state', { credentials: 'same-origin' }).then(r => r.json())`);
  check('bridge: playback has the title, episodeTitle and backdropUrl', snapshot.playback?.media.title === 'Проба сериала' && snapshot.playback.episodeTitle === 'Первая проба' && snapshot.playback.backdropUrl?.includes('a56-series'), JSON.stringify([snapshot.playback?.media.title, snapshot.playback?.episodeTitle, snapshot.playback?.backdropUrl]));
  await sleep(4_000);
  await page.click('button[aria-label="Следующая серия"]');
  await tv('next episode from the phone', value => value.playback?.episode === '1x2', 40_000);
  await page.text('С1 Э2 · Долгая проба', 30_000); await shot('now-series-next'); check('phone shows the next episode and its title', true);
  await page.see('.player'); await sleep(2_000); await range(100_000); await tv('seek in the episode', value => Math.abs((value.playback?.positionMs ?? 0) - 100_000) < 3_000);
  await sleep(2_000);
  await page.click('.stop'); await page.clickText('.sheet.confirm button', 'Остановить'); await tv('stopped', value => !value.playback);

  // ───── Mine ─────
  await tab('Моё'); await page.see('.continue-card .continue-title', 30_000); await page.see('.row'); await sleep(1_000); await shot('mine-favorites');
  const library = await page.evaluate(`(async () => { const state = await fetch('/api/state', { credentials: 'same-origin' }); const csrf = state.headers.get('X-CSRF-Token'); const body = await state.json();
    const reply = await fetch('/api/commands', { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf }, body: JSON.stringify({ id: crypto.randomUUID ? crypto.randomUUID() : '00000000-0000-4000-8000-0000000a5601', type: 'library.continue', args: {}, expectedProfileRevision: body.profile.revision }) }); return reply.json(); })()`);
  const items = library.result?.items ?? [];
  check('bridge: library items carry backdropUrl', items.length > 0 && items.every(item => item.backdropUrl?.includes('a56-')), JSON.stringify(items.map(item => [item.media.mediaKey, item.backdropUrl])));
  check('continue: both started titles', await page.evaluate(`(() => { const text = document.querySelector('.continue').innerText; return text.includes('Проба фильма') && text.includes('Проба сериала'); })()`), await page.evaluate(`document.querySelector('.continue').innerText`));
  check('favourite added on the card is listed', await page.evaluate(`document.querySelector('.library').innerText.includes('Проба фильма')`));
  await page.clickText('.mine-chips button', 'История'); await page.see('.row-more'); await sleep(500); await shot('mine-history');
  const count = await page.evaluate(`document.querySelectorAll('.row').length`);
  await page.evaluate(`[...document.querySelectorAll('.row')].find(row => row.innerText.includes('Проба сериала')).querySelector('.row-more').click()`);
  await page.clickText('.sheet-row', 'Удалить из истории'); await page.clickText('.sheet.confirm button', 'Удалить');
  await page.waitFor(`document.querySelectorAll('.row').length === ${count - 1}`);
  await tv('the removed episode left the history of the TV', value => !value.history.includes('tmdb:tv:910002/s1e2') && value.history.includes('tmdb:movie:910001'));
  await sleep(2_000); await shot('mine-after-remove');

  // ───── Profile ─────
  await page.click('.profile'); await page.see('.profile-sheet'); await page.clickText('.profile-row', 'Аня');
  const wrong = control.pin === '1111' ? '2222' : '1111';
  await fill('.pin input', wrong); await page.click('.profile-sheet button[type=submit]'); await page.text('Неверный ПИН'); await shot('profile-wrong');
  await tv('a wrong PIN keeps the profile', value => value.profile !== 'Аня');
  await fill('.pin input', control.pin); await page.click('.profile-sheet button[type=submit]'); await gone('.profile-sheet');
  await tv('the phone switched the profile of the TV', value => value.profile === 'Аня');
  await page.waitFor(`document.querySelector('.profile').getAttribute('aria-label').includes('Аня')`); await page.text('В избранном пусто', 30_000); await shot('profile-switched');
  check('the other profile has its own "Mine"', true);
  check('console: the secret never appears', !page.messages.some(message => message.includes(SECRET)));
  const errors = page.messages.filter(message => !/Failed to load resource|ERR_BLOCKED_BY_CLIENT/.test(message));
  check('console: no errors of the app', !errors.length, JSON.stringify(errors.slice(0, 5)));
  check('logcat has no password value', !adb(['logcat', '-d']).toLowerCase().includes(SECRET.toLowerCase()));
} catch (error) {
  check('run completed', false, String(error.stack).replaceAll(SECRET, '<secret>'));
  await shot('failure').catch(() => {});
} finally {
  await browser.close();
  writeFileSync(here('e2e-results.json'), JSON.stringify(results, null, 2).replaceAll(SECRET, '<secret>') + '\n');
  const failed = results.filter(result => !result.ok).length;
  console.log(`${results.length - failed}/${results.length} passed`);
  process.exitCode = failed ? 1 : 0;
}
