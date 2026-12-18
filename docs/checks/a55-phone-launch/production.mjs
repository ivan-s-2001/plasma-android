// The built bundle under the strict CSP, with /api and artwork proxied to the mock dev server.
// pnpm --dir remote-web build && node docs/checks/a55-phone-launch/production.mjs
import { readFile, writeFile } from 'node:fs/promises';
import { createServer, request } from 'node:http';
import { connect } from 'node:net';
import { extname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { launch, sleep } from './browser.mjs';

const MOCK = new URL(process.env.BASE || 'http://127.0.0.1:5197');
const dist = new URL('../../../build/remote-web/dist/remote/', import.meta.url);
const CSP = "default-src 'self'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' https:; connect-src 'self'; object-src 'none'; base-uri 'none'";
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.ttf': 'font/ttf', '.txt': 'text/plain' };
const server = createServer(async (req, res) => {
  const path = new URL(req.url, 'http://x').pathname;
  if (path.startsWith('/api/') || path.startsWith('/__mock/')) {
    const proxy = request({ host: MOCK.hostname, port: MOCK.port, path: req.url, method: req.method, headers: req.headers }, answer => { res.writeHead(answer.statusCode, answer.headers); answer.pipe(res); });
    return req.pipe(proxy);
  }
  // Static files with the SPA fallback the TV server provides.
  const file = path.startsWith('/assets/') && !path.includes('..') ? path.slice(1) : 'index.html';
  try { const body = await readFile(new URL(file, dist)); res.writeHead(200, { 'Content-Type': types[extname(file)] ?? 'application/octet-stream', 'Content-Security-Policy': CSP }); res.end(body); }
  catch { res.writeHead(404); res.end(); }
});
server.on('upgrade', (req, socket, head) => {
  const upstream = connect(Number(MOCK.port), MOCK.hostname, () => {
    upstream.write(`${req.method} ${req.url} HTTP/1.1\r\n${Object.entries(req.headers).map(([k, v]) => `${k}: ${v}`).join('\r\n')}\r\n\r\n`);
    upstream.write(head); socket.pipe(upstream).pipe(socket);
  });
  upstream.on('error', () => socket.destroy()); socket.on('error', () => upstream.destroy());
});
await new Promise(done => server.listen(0, '127.0.0.1', done));
const base = `http://127.0.0.1:${server.address().port}`;
await fetch(`${base}/__mock/scenario?name=demo`);
const browser = await launch();
const results = [];
const check = (name, ok, detail = '') => { results.push({ name, ok: !!ok, detail: String(detail) }); console.log(ok ? 'ok  ' : 'FAIL', name, detail); };
let page;
try {
  page = await browser.page();
  await page.send('Page.addScriptToEvaluateOnNewDocument', { source: `window.violations = []; document.addEventListener('securitypolicyviolation', e => violations.push(e.violatedDirective + ' ' + e.blockedURI));` });
  await page.goto(`${base}/search`); await page.text('Интерстеллар'); await sleep(300);
  const width = () => page.evaluate(`(() => { const bar = document.querySelector('.progress > span'); return bar.getBoundingClientRect().width / bar.parentElement.getBoundingClientRect().width; })()`);
  check('progress bar width is applied under style-src self', Math.abs(await width() - .64) < .02, await width());
  check('Inter 500/600 are loaded', await page.evaluate(`document.fonts.ready.then(() => ['500', '600'].every(w => [...document.fonts].some(f => f.family === 'Inter' && f.weight === w && f.status === 'loaded')))`));
  await page.evaluate(`[...document.querySelectorAll('.card')].find(c => c.textContent.includes('Одиссея')).click()`);
  await page.see('.details .grid'); await page.clickText('.btn', 'Выбрать раздачу'); await page.see('.release');
  await page.clickText('.release', 'HDRezka'); await page.waitFor(`location.pathname === '/now'`);
  check('search → card → release → launch works in the production bundle', true);
  await page.goto(`${base}/search/title/tmdb%3Atv%3A100/files/builtin.jac.red/show-web`); await page.see('.episode');
  check('SPA fallback serves a deep link', true);
  check('no CSP violations', !(await page.evaluate('window.violations')).length, JSON.stringify(await page.evaluate('window.violations')));
  check('no console errors', !page.messages.length, page.messages.join(' | '));
} catch (error) { check('script finished', false, error.stack); }
finally { await browser.close(); server.closeAllConnections(); server.close(); }
await writeFile(fileURLToPath(new URL('production.json', import.meta.url)), JSON.stringify({ date: new Date().toISOString(), csp: CSP, results }, null, 2) + '\n');
process.exit(results.every(r => r.ok) ? 0 : 1);
