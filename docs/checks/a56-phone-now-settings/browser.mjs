// Minimal Chrome DevTools driver for the A56 checks (copy of the A55 one): no dependencies, Node 24 WebSocket.
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const sleep = ms => new Promise(done => setTimeout(done, ms));

export async function launch() {
  const profile = mkdtempSync(join(tmpdir(), 'a56-chrome-'));
  const chrome = spawn(process.env.CHROME || '/usr/bin/google-chrome-stable', ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--hide-scrollbars', '--no-first-run', '--allow-file-access-from-files', 'about:blank'], { stdio: 'ignore' });
  const active = join(profile, 'DevToolsActivePort');
  for (let i = 0; i < 200 && !existsSync(active); i++) await sleep(50);
  const [port, path] = readFileSync(active, 'utf8').split('\n');
  const ws = new WebSocket(`ws://127.0.0.1:${port}${path}`);
  await new Promise((resolve, reject) => { ws.onopen = resolve; ws.onerror = reject; });
  let id = 0;
  const waiting = new Map(), listeners = [];
  ws.onmessage = event => {
    const message = JSON.parse(event.data);
    if (message.id) { const entry = waiting.get(message.id); waiting.delete(message.id); message.error ? entry.reject(new Error(message.error.message)) : entry.resolve(message.result); }
    else listeners.forEach(listener => listener(message));
  };
  const call = (method, params = {}, sessionId) => new Promise((resolve, reject) => { waiting.set(++id, { resolve, reject }); ws.send(JSON.stringify({ id, method, params, sessionId })); });
  const close = async () => { ws.close(); const exited = new Promise(done => chrome.once('exit', done)); chrome.kill(); await exited; // Chrome's helper processes may still be writing the profile for a moment.
    rmSync(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 }); };

  async function page({ width = 390, height = 844, scale = 2, safeTop = null, language = 'ru' } = {}) {
    const { browserContextId } = await call('Target.createBrowserContext');
    const { targetId } = await call('Target.createTarget', { url: 'about:blank', browserContextId });
    const { sessionId } = await call('Target.attachToTarget', { targetId, flatten: true });
    const send = (method, params) => call(method, params, sessionId);
    const messages = [], commands = [];
    listeners.push(message => {
      if (message.sessionId !== sessionId) return;
      const p = message.params;
      if (message.method === 'Runtime.consoleAPICalled' && ['error', 'warning'].includes(p.type)) messages.push(p.args.map(a => a.value ?? a.description).join(' '));
      if (message.method === 'Runtime.exceptionThrown') messages.push(p.exceptionDetails.exception?.description ?? p.exceptionDetails.text);
      if (message.method === 'Network.requestWillBeSent' && p.request.url.endsWith('/api/commands')) commands.push(JSON.parse(p.request.postData));
    });
    await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
    await send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: scale, mobile: true });
    await send('Emulation.setTouchEmulationEnabled', { enabled: true });
    const inject = [`try { localStorage.setItem('plasma.language', '${language}') } catch {}`];
    if (safeTop !== null) inject.push(`addEventListener('DOMContentLoaded', () => document.documentElement.style.setProperty('--safe-top', '${safeTop}px'))`);
    await send('Page.addScriptToEvaluateOnNewDocument', { source: inject.join(';') });
    const evaluate = async expression => {
      const { result, exceptionDetails } = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
      if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
      return result.value;
    };
    const waitFor = async (expression, timeout = 15_000) => {
      for (const end = Date.now() + timeout; Date.now() < end; await sleep(50)) if (await evaluate(`!!(${expression})`).catch(() => false)) return;
      throw new Error(`Timed out: ${expression}\n${await evaluate('document.body.innerText').catch(() => '')}\n${messages.join('\n')}`);
    };
    const q = selector => `document.querySelector(${JSON.stringify(selector)})`;
    return {
      messages, commands, evaluate, waitFor, send,
      goto: url => send('Page.navigate', { url }),
      see: (selector, timeout) => waitFor(q(selector), timeout),
      // Long Russian words carry soft hyphens; compare the visible letters.
      text: value => waitFor(`document.body.innerText.replaceAll('\\u00AD', '').includes(${JSON.stringify(value)})`),
      click: async selector => { await waitFor(`${q(selector)} && !${q(selector)}.disabled`); await evaluate(`${q(selector)}.click()`); },
      clickText: async (selector, value) => {
        const find = `[...document.querySelectorAll(${JSON.stringify(selector)})].find(e => e.textContent.replaceAll('\\u00AD', '').includes(${JSON.stringify(value)}) && !e.disabled)`;
        await waitFor(find); await evaluate(`${find}.click()`);
      },
      type: async (selector, value) => { await waitFor(q(selector)); await evaluate(`${q(selector)}.focus()`); await send('Input.insertText', { text: value }); },
      shot: async file => {
        await evaluate(`document.fonts.ready.then(() => Promise.all([...document.images].filter(i => !i.complete).map(i => new Promise(r => { i.onload = i.onerror = r }))))`);
        await sleep(250);
        const { data } = await send('Page.captureScreenshot', { format: 'png' });
        writeFileSync(file, Buffer.from(data, 'base64'));
      },
    };
  }
  return { page, close };
}
export { sleep };
