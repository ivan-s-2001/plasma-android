import { expect, it } from 'vitest';
import { createServer } from 'vite';
import { mockRemote } from '../scripts/mock';

it('mock serves A50 command fixtures and streams position, profile switch, disconnect', async () => {
  const server = await createServer({ configFile: false, plugins: [mockRemote()], server: { host: '127.0.0.1', port: 0 } });
  await server.listen();
  const address = server.httpServer!.address();
  const base = `http://127.0.0.1:${typeof address === 'object' && address?.port}`;
  let socket: WebSocket | undefined;
  try {
    const response = await fetch(`${base}/api/state`);
    expect(response.headers.get('X-CSRF-Token')).toBe('mock-session');
    const snapshot = await response.json();
    const body = JSON.stringify({ id: crypto.randomUUID(), type: 'catalog.search', args: { query: 'кириллица' } });
    const command = () => fetch(`${base}/api/commands`, { method: 'POST', body, headers: { 'X-CSRF-Token': 'mock-session' } }).then(r => r.json());
    const first = await command(); expect(first.result.items.length).toBeGreaterThan(0); expect(await command()).toEqual(first);
    expect((await fetch(`${base}/api/commands`, { method: 'POST', body })).status).toBe(403);
    const events: { type: string; sequence: number }[] = [];
    socket = new WebSocket(base.replace('http:', 'ws:') + '/api/events', ['csrf.mock-session']);
    await new Promise<void>((resolve, reject) => {
      let opened = false;
      socket!.onopen = () => { opened = true; };
      socket!.onmessage = e => events.push(JSON.parse(e.data));
      socket!.onclose = () => resolve();
      // An unclean disconnect is intentional in this fixture scenario.
      socket!.onerror = e => { if (!opened) reject(e); };
    });
    expect(events.filter(e => e.type === 'playback.position')).toHaveLength(10);
    expect(events.filter(e => e.type === 'profile.changed')).toHaveLength(1);
    expect(events.map(e => e.sequence)).toEqual(events.map((_, index) => snapshot.sequence + index + 1));
  } finally { socket?.close(); await server.close(); }
}, 20_000);

it('demo mock persists pinned search server across search.servers.select and list', async () => {
  const server = await createServer({ configFile: false, plugins: [mockRemote('demo')], server: { host: '127.0.0.1', port: 0 } });
  await server.listen();
  const address = server.httpServer!.address();
  const base = `http://127.0.0.1:${typeof address === 'object' && address?.port}`;
  const run = (type: string, args: object = {}) =>
    fetch(`${base}/api/commands`, {
      method: 'POST',
      headers: { 'X-CSRF-Token': 'mock-session', 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: crypto.randomUUID(), type, args }),
    }).then(r => r.json());
  try {
    const initial = await run('search.servers.list');
    expect(initial.result.sourceId).toBeNull();
    const targetId = initial.result.servers[0].id;
    const pinned = await run('search.servers.select', { id: targetId });
    expect(pinned.result.sourceId).toBe(targetId);
    const after = await run('search.servers.list');
    expect(after.result.sourceId).toBe(targetId);
    const unpinned = await run('search.servers.select', { id: null });
    expect(unpinned.result.sourceId).toBeNull();
  } finally { await server.close(); }
}, 20_000);
