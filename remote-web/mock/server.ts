/** Scenario server for the phone screens: `MOCK=1 MOCK_SCENARIO=demo pnpm dev`.
 * Switch while running: `GET /__mock/scenario?name=empty`; the TV remote changing the profile:
 * `GET /__mock/profile`. Development only.
 */
import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import type { Duplex } from 'node:stream';
import type { Plugin } from 'vite';
import type { ErrorCode, MediaSummary, Operation, OperationResult } from '../src/protocol/v1';
import * as data from './data.ts';
import { createTv, TV_SCENARIOS } from './tv.ts';

export const SCENARIOS = ['demo', 'empty', 'error', 'long', 'slow', 'unpaired', 'noprofile', 'offline', ...TV_SCENARIOS] as const;
export type Scenario = typeof SCENARIOS[number];
const COOKIE = 'plasma-mock=paired';
const CODE = '123456';
const TOKEN = 'mock-token';

interface Pending { readyAt: number; startedAt: number; result?: OperationResult; error?: { code: ErrorCode; message: string }; play?: { type: string; mediaKey: string; done?: Operation } }

export function scenarioRemote(initial: string, delays = { search: 1_200, slow: 15_000 }): Plugin {
  const known = (name: string | null | undefined): Scenario => SCENARIOS.find(entry => entry === name) ?? 'demo';
  let scenario = known(initial);
  let failures = 0, operations = 0;
  const sockets = new Set<Duplex>();
  let snapshot = structuredClone(data.snapshot);
  /** Unmasked text frame; mock events are far shorter than 64 KB. */
  const publish = (message: unknown) => {
    const payload = Buffer.from(JSON.stringify(message));
    const header = payload.length < 126 ? Buffer.from([0x81, payload.length]) : Buffer.from([0x81, 126, payload.length >> 8, payload.length & 255]);
    sockets.forEach(socket => socket.write(Buffer.concat([header, payload])));
  };
  const pending = new Map<string, Pending>();
  const favourites = new Set<string>();
  const commands = new Map<string, unknown>();
  const tv = createTv({
    scenario: () => scenario,
    snapshot: () => snapshot,
    emit: (patch, type, payload) => {
      snapshot = { ...snapshot, ...patch, sequence: snapshot.sequence + 1 };
      publish({ epoch: snapshot.epoch, sequence: snapshot.sequence, type, data: payload });
    },
  });
  /** A fresh TV for the current scenario. */
  const restart = () => { snapshot = structuredClone(data.snapshot); snapshot.playback = tv.reset(); };
  restart();

  const send = (res: ServerResponse, status: number, body: unknown) => {
    res.statusCode = status; res.setHeader('Content-Type', 'application/json'); res.end(JSON.stringify(body));
  };
  const error = (code: ErrorCode, message: string) => ({ error: { code, message } });
  const wait = (ms: number) => new Promise<void>(done => setTimeout(done, ms));
  const body = (req: IncomingMessage) => new Promise<any>((resolve, reject) => {
    let text = '';
    req.on('data', chunk => { text += chunk; if (text.length > 16_384) req.destroy(); });
    req.on('end', () => { try { resolve(JSON.parse(text)); } catch (cause) { reject(cause); } });
  });
  const paired = (req: IncomingMessage) => scenario !== 'unpaired' || !!req.headers.cookie?.includes(COOKIE);
  const operate = (result: OperationResult, failure?: Pending['error'], play?: Pending['play']) => {
    const operationId = `mock-operation-${++operations}`;
    const now = Date.now();
    const slow = scenario === 'slow' || !!play && scenario === 'prepare';
    pending.set(operationId, { startedAt: now, readyAt: now + (slow ? delays.slow : delays.search), result, error: failure, play });
    if (play) tv.queued(operationId);
    return { operationId };
  };
  const page = (items: MediaSummary[], number: number) => {
    if (scenario === 'empty') return { items: [], page: 1, totalPages: 0 };
    // Further pages repeat the list under new keys so that scrolling can be tried.
    return { page: number, totalPages: 3, items: number === 1 ? items : items.map(item => ({ ...item, mediaKey: `${item.mediaKey}${number}0000` })) };
  };

  async function command(type: string, args: any, confirmed: boolean): Promise<object> {
    if (scenario === 'slow' && (type.startsWith('catalog.') || type === 'releases.files' || type.startsWith('library.') || type === 'settings.schema')) await wait(Math.min(delays.slow, 4_000));
    const long = scenario === 'long';
    const handled = tv.command(type, args, confirmed);
    if (handled) return handled;
    switch (type) {
      case 'catalog.genres': return { result: { genres: data.genres } };
      case 'catalog.search': case 'catalog.browse': {
        if (scenario === 'error') return error('UNREACHABLE', 'TMDB не отвечает');
        const all = long ? data.longTitles : args.type === 'tv' ? data.shows : data.movies;
        const query = String(args.query ?? '').toLowerCase();
        // "космос" stands for a free-text query that matches the whole demo list.
        return { result: page(query && !query.includes('космос') ? all.filter(item => item.title.toLowerCase().includes(query)) : all, args.page ?? 1) };
      }
      case 'catalog.details': return { result: { details: data.details(args.mediaKey, long, favourites.has(args.mediaKey)) } };
      case 'catalog.season': {
        const list = scenario === 'empty' ? [] : data.episodes(args.season);
        return { result: { episodes: long ? list.map(episode => ({ ...episode, stillUrl: null, title: 'Сверхъестественное противостояние человечества и достопримечательности' })) : list } };
      }
      case 'releases.search': {
        const items = scenario === 'empty' ? [] : args.mediaKey.startsWith('tmdb:tv:') ? data.showReleases : data.movieReleases;
        // Like the TV coordinator: the results carry the source the search used (args or the pinned mode).
        const list = tv.command('search.servers.list', {}, false) as { result?: { sourceId?: string | null } } | undefined;
        const sourceId = args.sourceId ?? list?.result?.sourceId ?? items[0]?.sourceId;
        const shown = items.map(item => ({ ...item, sourceId }));
        const titled = long ? shown.map(item => ({ ...item, title: `${item.title} | Сверхъестественное противостояние человечества и искусственного интеллекта`, voices: ['Профессиональный многоголосый закадровый перевод', ...(item.voices ?? [])] })) : shown;
        return operate({ commandType: 'releases.search', result: { items: titled } }, scenario === 'error' ? { code: 'UNREACHABLE', message: 'jac.red не отвечает' } : undefined);
      }
      case 'releases.files':
        if (scenario === 'error') return error('TIMEOUT', 'Метаданные раздачи не получены');
        return { result: { infoHash: '0123456789abcdef0123456789abcdef01234567', files: scenario === 'empty' ? [] : data.files(args.releaseId) } };
      case 'play.auto': case 'play.release':
        if (scenario === 'error') return error('NOT_CONFIGURED', 'Укажите адрес TorrServer на ТВ');
        return operate({ commandType: type, result: { sessionId: 'mock-playback' } }, undefined, { type, mediaKey: args.mediaKey });
      case 'favorite.toggle': {
        const favorite = !favourites.delete(args.mediaKey);
        if (favorite) favourites.add(args.mediaKey);
        return { result: { favorite } };
      }
      default: {
        const file = new URL(`../fixtures/v1/commands/${type}.response.json`, import.meta.url);
        if (!/^[a-z]+(\.[a-zA-Z]+)+$/.test(type) || !existsSync(file)) return error('UNSUPPORTED', 'Mock fixture unavailable');
        const { id: _, ...rest } = JSON.parse(readFileSync(file, 'utf8'));
        return rest;
      }
    }
  }

  return { name: 'plasma-scenario-server', configureServer(server) {
    server.middlewares.use((req, res, next) => {
      const url = new URL(req.url ?? '/', 'http://mock');
      if (url.pathname === '/__mock/scenario') {
        scenario = known(url.searchParams.get('name')); failures = 0; pending.clear(); commands.clear(); favourites.clear();
        restart();
        res.setHeader('Set-Cookie', 'plasma-mock=; Path=/; Max-Age=0');
        // "offline": the TV disappears, the open page keeps what it already shows.
        if (scenario === 'offline') sockets.forEach(socket => socket.destroy());
        return send(res, 200, { scenario });
      }
      if (url.pathname === '/__mock/profile') {
        snapshot = { ...snapshot, sequence: snapshot.sequence + 1, profile: { ...snapshot.profile, revision: snapshot.profile.revision + 1 } };
        publish({ epoch: snapshot.epoch, sequence: snapshot.sequence, type: 'profile.changed', data: { profile: snapshot.profile } });
        return send(res, 200, { revision: snapshot.profile.revision });
      }
      const art = /^\/__mock\/art\/([\w-]+)\.svg$/.exec(url.pathname);
      if (art) { res.setHeader('Content-Type', 'image/svg+xml'); return res.end(data.artwork(art[1])); }
      if (!url.pathname.startsWith('/api/')) return next();
      // An unreachable TV drops the connection instead of answering.
      if (scenario === 'offline') return req.socket.destroy();
      void (async () => {
        if (url.pathname === '/api/pair' && req.method === 'POST') {
          const request = await body(req);
          if (failures >= 8) { failures = 0; return send(res, 429, { id: null, ...error('RATE_LIMITED', 'Too many attempts') }); }
          if (request.code !== CODE && request.token !== TOKEN) { failures++; return send(res, 401, { id: null, ...error('UNAUTHORIZED', 'Wrong code') }); }
          failures = 0;
          res.setHeader('Set-Cookie', `${COOKIE}; Path=/; HttpOnly; SameSite=Strict`);
          return send(res, 200, {});
        }
        if (!paired(req)) return send(res, 401, { id: null, ...error('UNAUTHORIZED', 'Not paired') });
        res.setHeader('X-CSRF-Token', 'mock-session');
        if (url.pathname === '/api/state') return send(res, 200, scenario === 'noprofile' ? { ...snapshot, epoch: 'demo-noprofile', profile: { ...snapshot.profile, activeId: null } } : snapshot);
        const operation = /^\/api\/operations\/([\w-]+)$/.exec(url.pathname)?.[1];
        if (operation) {
          const entry = pending.get(operation);
          if (!entry) return send(res, 404, { id: null, ...error('NOT_FOUND', 'Unknown operation') });
          const now = Date.now();
          if (entry.play) {
            if (now < entry.readyAt) return send(res, 200, tv.preparing(operation, (now - entry.startedAt) / (entry.readyAt - entry.startedAt)));
            entry.play.done ??= tv.launched(entry.play.type, entry.play.mediaKey, operation);
            return send(res, 200, entry.play.done);
          }
          if (now < entry.readyAt) return send(res, 200, { operationId: operation, state: 'running', progress: { stage: 'searching', ...(scenario === 'slow' ? { fraction: (now - entry.startedAt) / (entry.readyAt - entry.startedAt) } : {}) } });
          return send(res, 200, entry.error ? { operationId: operation, state: 'failed', error: entry.error } : { operationId: operation, state: 'succeeded', result: entry.result });
        }
        if (url.pathname !== '/api/commands' || req.method !== 'POST') return send(res, 404, {});
        if (req.headers['x-csrf-token'] !== 'mock-session') return send(res, 403, { id: null, ...error('CSRF', 'CSRF token required') });
        const request = await body(req);
        // The TV refuses a command made for an earlier profile revision.
        if (request.expectedProfileRevision !== undefined && request.expectedProfileRevision !== snapshot.profile.revision) return send(res, 200, { id: request.id, ...error('PROFILE_CHANGED', 'Profile changed') });
        if (!commands.has(request.id)) commands.set(request.id, { id: request.id, ...await command(request.type, request.args, request.confirmed === true) });
        // Like the real TV: the events of a launch reach the phone before the answer to its command.
        if (request.type.startsWith('play.')) await wait(50);
        return send(res, 200, commands.get(request.id));
      })().catch(() => send(res, 400, { id: null, ...error('BAD_REQUEST', 'Bad request') }));
    });
    // A quiet event stream: the scenarios change only on request.
    server.httpServer?.on('upgrade', (req: IncomingMessage, socket: Duplex) => {
      if (req.url !== '/api/events') return;
      if (scenario === 'offline' || !paired(req) || !req.headers['sec-websocket-protocol']?.split(',').map(entry => entry.trim()).includes('csrf.mock-session')) { socket.destroy(); return; }
      const accept = createHash('sha1').update(req.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
      socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\nSec-WebSocket-Protocol: csrf.mock-session\r\n\r\n`);
      sockets.add(socket);
      socket.on('error', () => socket.destroy());
      socket.on('data', chunk => { if ((chunk[0] & 15) === 8) socket.end(); });
      socket.on('close', () => sockets.delete(socket));
    });
    const clock = setInterval(() => { if (sockets.size) tv.second(); }, 1_000);
    server.httpServer?.once('close', () => { clearInterval(clock); sockets.forEach(socket => socket.destroy()); });
  } };
}
