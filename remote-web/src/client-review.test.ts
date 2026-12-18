import { afterEach, expect, it, vi } from 'vitest';
import { RemoteClient, RemoteRequestError, RequestTimeout, type Socket } from './client';
import idle from '../fixtures/v1/snapshots/idle.json';
const owned: RemoteClient[] = [];
afterEach(() => { owned.splice(0).forEach(c => c.dispose()); vi.useRealTimers(); vi.unstubAllGlobals(); });
function setup(options = {}) {
  const fetcher = vi.fn<typeof fetch>().mockImplementation(async () => new Response(JSON.stringify(idle), { headers: { 'X-CSRF-Token': 'fixture-token' } }));
  const sockets: Socket[] = [];
  const client = new RemoteClient({ baseUrl: 'http://tv.local', fetch: fetcher, socket: () => {
    const socket = { onopen: null, onclose: null, onmessage: null, onerror: null, close: vi.fn() };
    sockets.push(socket); return socket;
  }, requestTimeoutMs: 100, ...options });
  owned.push(client); return { client, fetcher, sockets };
}
it('times out an isolated LAN request, aborts it and releases refresh ownership', async () => {
  vi.useFakeTimers(); const { client, fetcher } = setup();
  fetcher.mockImplementationOnce(() => new Promise(() => {}));
  const start = client.start(); await vi.advanceTimersByTimeAsync(100); await start;
  expect(client.state.status).toBe('offline'); expect(fetcher.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await client.refresh(); expect(client.state.snapshot).toEqual(idle);
});
it('bounds response body reading as well as response headers', async () => {
  vi.useFakeTimers(); const { client, fetcher } = setup();
  fetcher.mockResolvedValueOnce({ json: () => new Promise(() => {}) } as Response);
  const start = client.start(); await vi.advanceTimersByTimeAsync(100); await start;
  expect(client.state.status).toBe('offline');
});
it('retries a timed-out command with the same UUID and bounds both attempts', async () => {
  vi.useFakeTimers(); const { client, fetcher } = setup(); await client.start();
  fetcher.mockImplementation(() => new Promise(() => {}));
  const command = client.command('favorite.toggle', { mediaKey: 'tmdb:movie:1' }).catch(e => e);
  await vi.advanceTimersByTimeAsync(200);
  expect(await command).toBeInstanceOf(RequestTimeout);
  expect(fetcher.mock.calls[1][1]?.body).toBe(fetcher.mock.calls[2][1]?.body);
});
it('preserves non-2xx error envelopes, nullable id and retryAfterMs', async () => {
  const { client, fetcher } = setup(); await client.start();
  const body = { id: null, error: { code: 'PIN_LOCKED', message: 'Wait', retryAfterMs: 1234 } };
  fetcher.mockResolvedValueOnce(new Response(JSON.stringify(body), { status: 403 }));
  expect(await client.command('profiles.switch', { profileId: 'p' })).toEqual(body);
  fetcher.mockResolvedValueOnce(new Response(JSON.stringify(body), { status: 429 }));
  await expect(client.operation('operation')).rejects.toMatchObject({ status: 429, id: null, error: body.error });
});
it('refreshes CSRF from state after 403 and repeats the unchanged command', async () => {
  const { client, fetcher } = setup(); await client.start();
  fetcher.mockResolvedValueOnce(new Response(JSON.stringify({ id: null, error: { code: 'CSRF', message: 'Expired' } }), { status: 403 }))
    .mockResolvedValueOnce(new Response(JSON.stringify(idle), { headers: { 'X-CSRF-Token': 'new-fixture-token' } }))
    .mockResolvedValueOnce(new Response(JSON.stringify({ id: 'result', result: { favorite: true } })));
  await client.command('favorite.toggle', { mediaKey: 'tmdb:movie:1' });
  expect(fetcher.mock.calls[1][1]?.body).toBe(fetcher.mock.calls[3][1]?.body);
  expect(fetcher.mock.calls[3][1]?.headers).toHaveProperty('X-CSRF-Token', 'new-fixture-token');
});
it('processes cursorless revocation immediately even during a snapshot and a full event queue', async () => {
  const { client, fetcher, sockets } = setup(); await client.start();
  fetcher.mockImplementationOnce(() => new Promise(() => {}));
  const refresh = client.refresh();
  for (let n = 0; n < 260; n++) client.receive({ epoch: idle.epoch, sequence: idle.sequence + n + 1, type: 'library.changed', data: { revision: n } });
  client.receive({ type: 'session.revoked', data: { reason: 'disabled' } });
  await refresh;
  expect(client.state).toEqual({ status: 'pairing' }); expect(sockets[0].close).toHaveBeenCalled();
});
it('overlapping starts create one socket and a later restart detaches the old socket', async () => {
  const { client, fetcher, sockets } = setup(); fetcher.mockImplementationOnce(() => new Promise(() => {}));
  await Promise.all([client.start(), client.start()]);
  expect(sockets).toHaveLength(1);
  await client.start(); expect(sockets).toHaveLength(2);
  expect(sockets[0].onmessage).toBeNull(); expect(sockets[0].onclose).toBeNull();
  client.dispose(); expect(sockets.every(s => vi.mocked(s.close).mock.calls.length === 1)).toBe(true);
});
it('times out opening but probes a silent live socket without closing it', async () => {
  vi.useFakeTimers(); const { client, sockets } = setup({ socketTimeoutMs: 100 }); await client.start();
  await vi.advanceTimersByTimeAsync(100); expect(sockets[0].close).toHaveBeenCalled(); expect(client.state.status).toBe('offline');
  await vi.advanceTimersByTimeAsync(500); sockets[1].onopen?.();
  await vi.advanceTimersByTimeAsync(30_000); expect(sockets[1].close).not.toHaveBeenCalled();
});
it('publishes the new profile revision before invalidating view data', async () => {
  let observed: number | undefined;
  const { client } = setup({ onInvalidate: () => { observed = client.state.snapshot?.profile.revision; } });
  await client.start();
  client.receive({ type: 'profile.changed', epoch: idle.epoch, sequence: idle.sequence + 1, data: { profile: { ...idle.profile, revision: 123 } } });
  expect(observed).toBe(123);
});
it('resumes on online/visible and removes lifecycle listeners on dispose', async () => {
  const windowEvents = new EventTarget(), documentEvents = Object.assign(new EventTarget(), { visibilityState: 'visible' });
  vi.stubGlobal('window', windowEvents); vi.stubGlobal('document', documentEvents);
  const { client, fetcher } = setup(); await client.start();
  windowEvents.dispatchEvent(new Event('online')); await vi.waitFor(() => expect(fetcher).toHaveBeenCalledTimes(2));
  await client.refresh(); await Promise.resolve();
  documentEvents.dispatchEvent(new Event('visibilitychange')); await vi.waitFor(() => expect(fetcher).toHaveBeenCalledTimes(3));
  client.dispose(); windowEvents.dispatchEvent(new Event('online')); expect(fetcher).toHaveBeenCalledTimes(3);
});
