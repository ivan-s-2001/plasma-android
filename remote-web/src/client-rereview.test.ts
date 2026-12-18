import { afterEach, expect, it, vi } from 'vitest';
import { RemoteClient, type ClientOptions, type Socket } from './client';
import idle from '../fixtures/v1/snapshots/idle.json';
const owned: RemoteClient[] = [];
afterEach(() => { owned.splice(0).forEach(c => c.dispose()); vi.useRealTimers(); vi.unstubAllGlobals(); });
const snapshot = () => new Response(JSON.stringify(idle), { headers: { 'X-CSRF-Token': 'fixture-token' } });
function setup(options: ClientOptions = {}) {
  const fetcher = vi.fn<typeof fetch>().mockImplementation(async () => snapshot());
  const sockets: Socket[] = [], statuses: string[] = [];
  const client = new RemoteClient({ baseUrl: 'http://tv.local', fetch: fetcher, onState: s => statuses.push(s.status), socket: () => {
    const socket: Socket = { onopen: null, onclose: null, onmessage: null, onerror: null, close: vi.fn() };
    sockets.push(socket); return socket;
  }, ...options });
  owned.push(client); return { client, fetcher, sockets, statuses };
}
it('keeps a healthy idle TV connected for 100 seconds with one socket', async () => {
  vi.useFakeTimers(); const { client, fetcher, sockets, statuses } = setup(); await client.start();
  sockets[0].onopen?.(); await client.refresh(); statuses.length = 0;
  await vi.advanceTimersByTimeAsync(100_000);
  expect(client.state.status).toBe('connected'); expect(statuses.every(s => s === 'connected')).toBe(true);
  expect(sockets).toHaveLength(1); expect(sockets[0].close).not.toHaveBeenCalled(); expect(fetcher.mock.calls.length).toBeGreaterThanOrEqual(5);
});
it('replaces a subscription with missing events without publishing offline', async () => {
  vi.useFakeTimers(); const { client, fetcher, sockets, statuses } = setup(); await client.start(); sockets[0].onopen?.(); await client.refresh(); statuses.length = 0;
  fetcher.mockResolvedValueOnce(new Response(JSON.stringify({ ...idle, sequence: idle.sequence + 1 })));
  await vi.advanceTimersByTimeAsync(30_000);
  expect(sockets).toHaveLength(2); expect(sockets[0].close).toHaveBeenCalledOnce(); expect(statuses).not.toContain('offline');
});
it('marks an idle connection offline only when the state probe fails', async () => {
  vi.useFakeTimers(); const { client, fetcher, sockets } = setup(); await client.start(); sockets[0].onopen?.(); await client.refresh();
  fetcher.mockRejectedValueOnce(new TypeError('network disconnected'));
  await vi.advanceTimersByTimeAsync(30_000);
  expect(client.state.status).toBe('offline'); expect(client.state.snapshot).toEqual(idle); expect(sockets[0].close).toHaveBeenCalledOnce();
});
it.each(['online', 'visibilitychange'])('preserves an in-flight command on %s and delivers its id', async event => {
  const windowEvents = new EventTarget(), documentEvents = Object.assign(new EventTarget(), { visibilityState: 'visible' });
  vi.stubGlobal('window', windowEvents); vi.stubGlobal('document', documentEvents);
  const { client, fetcher, statuses } = setup(); await client.start(); statuses.length = 0;
  let complete!: (response: Response) => void;
  fetcher.mockImplementationOnce(() => new Promise(resolve => { complete = resolve; }));
  const command = client.command('favorite.toggle', { mediaKey: 'tmdb:movie:1' });
  const request = fetcher.mock.calls[1][1]!, id = JSON.parse(request.body as string).id;
  (event === 'online' ? windowEvents : documentEvents).dispatchEvent(new Event(event));
  await client.refresh(); expect(request.signal?.aborted).toBe(false); expect(statuses).not.toContain('connecting');
  complete(new Response(JSON.stringify({ id, result: { favorite: true } })));
  expect(await command).toEqual({ id, result: { favorite: true } });
  expect(fetcher.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(1);
});
it.each(['releases.files', 'settings.test', 'sync.connect'] as const)('allows %s to outlast the backend wait', async type => {
  vi.useFakeTimers(); const { client, fetcher, sockets } = setup(); await client.start(); sockets[0].onopen?.(); await client.refresh();
  let resolved = false;
  fetcher.mockImplementation(async (url, init) => {
    if (!String(url).endsWith('/api/commands')) return snapshot();
    const { id } = JSON.parse(init!.body as string);
    return await new Promise(resolve => setTimeout(() => resolve(new Response(JSON.stringify({ id, operationId: 'fixture-operation' }))), type === 'settings.test' ? 95_000 : 65_000));
  });
  const args = type === 'releases.files' ? { mediaKey: 'tmdb:movie:1', sourceId: 'fixture-source', releaseId: 'fixture-release' } : type === 'settings.test' ? { target: 'torrServer' as const } : { providerId: 'google-drive' };
  const command = client.command(type, args).then(result => { resolved = true; return result; });
  await vi.advanceTimersByTimeAsync(60_000); expect(resolved).toBe(false);
  await vi.advanceTimersByTimeAsync(type === 'settings.test' ? 35_000 : 5000);
  expect((await command).operationId).toBe('fixture-operation');
  expect(fetcher.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(1);
});
it.each([new TypeError('body interrupted'), new SyntaxError('Unexpected end of JSON input')])('retries a broken 200 body preserving the command id: %s', async error => {
  const { client, fetcher } = setup(); await client.start();
  fetcher.mockResolvedValueOnce({ ok: true, json: async () => { throw error; } } as Response);
  fetcher.mockImplementationOnce(async (_, init) => new Response(JSON.stringify({ id: JSON.parse(init!.body as string).id, result: { favorite: true } })));
  const result = await client.command('favorite.toggle', { mediaKey: 'tmdb:movie:1' });
  expect(result.result).toEqual({ favorite: true }); expect(fetcher.mock.calls[1][1]?.body).toBe(fetcher.mock.calls[2][1]?.body);
});
it('retries a broken operation GET body instead of returning null', async () => {
  const { client, fetcher } = setup(); await client.start();
  fetcher.mockResolvedValueOnce({ ok: true, json: async () => { throw new TypeError('body interrupted'); } } as Response)
    .mockResolvedValueOnce(new Response(JSON.stringify({ operationId: 'fixture-operation', state: 'running' })));
  expect(await client.operation('fixture-operation')).toEqual({ operationId: 'fixture-operation', state: 'running' });
  expect(fetcher.mock.calls[1][0]).toBe(fetcher.mock.calls[2][0]);
});
