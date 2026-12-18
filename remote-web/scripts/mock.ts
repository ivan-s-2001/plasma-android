import type { Plugin } from 'vite';
import { readFileSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import type { BackendSnapshot, DomainEventType, StateSnapshot } from '../src/protocol/v1';
import { scenarioRemote } from '../mock/server.ts';

const fixture = (path: string) => JSON.parse(readFileSync(new URL(`../fixtures/v1/${path}.json`, import.meta.url), 'utf8'));
/** Development only. No mock code or fixture credentials enter the production bundle. */
export function mockRemote(scenario = process.env.MOCK_SCENARIO): Plugin {
  // Screen scenarios (mock/server.ts); without one the A54 fixture stream below stays as it was.
  if (scenario) return scenarioRemote(scenario);
  const { epoch, sequence, ...backend } = fixture('snapshots/series') as StateSnapshot;
  const state: BackendSnapshot = backend;
  let cursor = sequence;
  const commands = new Map<string, unknown>();
  return { name: 'plasma-fixture-server', configureServer(server) {
    server.middlewares.use((req, res, next) => {
      if (!req.url?.startsWith('/api/')) return next();
      res.setHeader('Content-Type', 'application/json');
      res.setHeader('X-CSRF-Token', 'mock-session');
      if (req.url === '/api/state') return res.end(JSON.stringify({ ...state, epoch, sequence: cursor }));
      if (req.url.startsWith('/api/operations/')) return res.end(JSON.stringify(fixture('operations/succeeded')));
      if (req.url !== '/api/commands' || req.method !== 'POST') { res.statusCode = 404; return res.end('{}'); }
      if (req.headers['x-csrf-token'] !== 'mock-session') { res.statusCode = 403; return res.end(JSON.stringify({ id: null, error: { code: 'CSRF', message: 'CSRF token required' } })); }
      let body = '';
      req.on('data', chunk => { body += chunk; if (body.length > 16384) req.destroy(); });
      req.on('end', () => {
        try {
          const command = JSON.parse(body);
          if (commands.has(command.id)) return res.end(JSON.stringify(commands.get(command.id)));
          if (!/^[a-z]+\.[a-zA-Z]+$/.test(command.type)) throw new Error('type');
          const path = `commands/${command.type}.response`;
          const response = existsSync(new URL(`../fixtures/v1/${path}.json`, import.meta.url)) ? { ...fixture(path), id: command.id } : { id: command.id, error: { code: 'UNSUPPORTED', message: 'Mock fixture unavailable' } };
          commands.set(command.id, response);
          res.end(JSON.stringify(response));
        } catch { res.statusCode = 400; res.end('{}'); }
      });
    });
    // Tiny server-to-client development socket. Production transport belongs to A51.
    const upgrade = (req: import('node:http').IncomingMessage, socket: import('node:stream').Duplex) => {
      if (req.url !== '/api/events') return;
      if (!req.headers['sec-websocket-protocol']?.split(',').map(x => x.trim()).includes('csrf.mock-session')) { socket.destroy(); return; }
      const accept = createHash('sha1').update(req.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
      socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\nSec-WebSocket-Protocol: csrf.mock-session\r\n\r\n`);
      let ticks = 0;
      const send = (type: DomainEventType, data: unknown) => {
        const payload = Buffer.from(JSON.stringify({ epoch, sequence: ++cursor, type, data }));
        const header = payload.length < 126 ? Buffer.from([0x81, payload.length]) : Buffer.from([0x81, 126, payload.length >> 8, payload.length & 255]);
        socket.write(Buffer.concat([header, payload]));
      };
      const timer = setInterval(() => {
        ticks++;
        if (state.playback) {
          state.playback.positionMs += 1000;
          send('playback.position', { sessionId: state.playback.sessionId, positionMs: state.playback.positionMs, durationMs: state.playback.durationMs });
        }
        if (ticks === 5) {
          state.profile = { ...state.profile, revision: state.profile.revision + 1, profiles: state.profile.profiles.map(p => ({ ...p, name: p.name === 'Другой профиль' ? 'Тестовый профиль' : 'Другой профиль' })) };
          send('profile.changed', { profile: state.profile });
        }
        if (ticks === 10) socket.destroy();
      }, 1000);
      socket.on('error', () => socket.destroy());
      socket.on('data', data => { if ((data[0] & 15) === 8) socket.end(); });
      const cleanup = () => { clearInterval(timer); socket.destroy(); };
      socket.on('close', () => { clearInterval(timer); server.httpServer?.removeListener('close', cleanup); });
      server.httpServer?.once('close', cleanup);
    };
    server.httpServer?.on('upgrade', upgrade);
  } };
}
