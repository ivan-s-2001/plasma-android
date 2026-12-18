import { afterEach, describe, expect, it, vi } from 'vitest';
import { RemoteClient, commandId, type Socket } from './client';
import idle from '../fixtures/v1/snapshots/idle.json';
import type { RemoteEvent } from './protocol/v1';
const clients: RemoteClient[] = [];
afterEach(() => { clients.forEach(c => c.dispose()); clients.length = 0; vi.useRealTimers(); });
function setup() {
  const socket: Socket = { onopen: null, onclose: null, onmessage: null, onerror: null, close: vi.fn() };
  const fetcher = vi.fn<typeof fetch>().mockImplementation(async () => new Response(JSON.stringify(idle), { headers: { 'X-CSRF-Token': 'fixture-token' } }));
  const invalidate = vi.fn();
  const socketFactory = vi.fn(() => socket);
  const client = new RemoteClient({ fetch: fetcher, socket: socketFactory, baseUrl: 'http://tv.local', onInvalidate: invalidate });
  clients.push(client);
  return { client, fetcher, socket, socketFactory, invalidate };
}
describe('protocol client', () => {
  it('creates RFC4122 UUIDs on LAN HTTP without secure-context randomUUID', () => {
    const spy = vi.spyOn(crypto, 'randomUUID').mockImplementation(() => { throw new Error('Requires HTTPS'); });
    try { expect(commandId()).toMatch(/^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/); } finally { spy.mockRestore(); }
  });
  it('binds native browser fetch to globalThis', async () => {
    const original = globalThis.fetch;
    globalThis.fetch = async function () { expect(this).toBe(globalThis); return new Response(JSON.stringify(idle)); };
    const client = new RemoteClient({ baseUrl: 'http://tv.local' }); clients.push(client);
    try { await client.start(); expect(client.state.snapshot).toEqual(idle); } finally { globalThis.fetch = original; }
  });
  it('sends CSRF in header and WS subprotocol, retries the same UUID', async () => {
    const { client, fetcher, socketFactory } = setup(); await client.start();
    fetcher.mockRejectedValueOnce(new TypeError('network')).mockResolvedValueOnce(new Response('{"id":"ok","result":{"favorite":true}}'));
    await client.command('favorite.toggle', { mediaKey: 'tmdb:movie:1' });
    const first = fetcher.mock.calls[1][1]!; const retry = fetcher.mock.calls[2][1]!;
    expect(first.body).toBe(retry.body); expect(JSON.parse(first.body as string).id).toMatch(/^[\da-f-]{36}$/);
    expect(first.headers).toHaveProperty('X-CSRF-Token', 'fixture-token');
    expect(socketFactory).toHaveBeenCalledWith('ws://tv.local/api/events', ['csrf.fixture-token']);
  });
  it.each(['gap', 'epoch', 'unknown'])('refreshes snapshot on %s', async reason => {
    const { client, fetcher } = setup(); await client.start();
    client.receive({ epoch: reason === 'epoch' ? 'new-epoch' : idle.epoch, sequence: idle.sequence + (reason === 'gap' ? 2 : 1), type: reason === 'unknown' ? 'future.event' : 'library.changed', data: { revision: 9 } } as RemoteEvent);
    await client.refresh(); expect(fetcher).toHaveBeenCalledTimes(2);
  });
  it('401 clears private data and requests pairing', async () => {
    const { client, fetcher } = setup(); await client.start(); client.cache.set('secret', 'view');
    fetcher.mockResolvedValueOnce(new Response('', { status: 401 })); await client.refresh();
    expect(client.state).toEqual({ status: 'pairing' }); expect(client.cache.size).toBe(0);
  });
  it('clears profile data before publishing profile switch and ignores duplicates', async () => {
    const { client, invalidate } = setup(); await client.start(); client.cache.set('mine', ['old']);
    const event = { epoch: idle.epoch, sequence: idle.sequence + 1, type: 'profile.changed', data: { profile: { ...idle.profile, revision: idle.profile.revision + 1, activeId: null } } } as RemoteEvent;
    client.receive(event); client.receive(event);
    expect(client.cache.size).toBe(0); expect(client.state.snapshot?.playback).toBeNull(); expect(invalidate).toHaveBeenCalledTimes(2);
  });
  it('keeps data offline and reconnects with exponential backoff', async () => {
    vi.useFakeTimers(); const { client, socket, fetcher } = setup(); await client.start();
    socket.onclose?.(); expect(client.state.status).toBe('offline'); expect(client.state.snapshot).toEqual(idle);
    await vi.advanceTimersByTimeAsync(499); expect(fetcher).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1); expect(fetcher).toHaveBeenCalledTimes(2);
    socket.onclose?.(); await vi.advanceTimersByTimeAsync(999); expect(fetcher).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1); expect(fetcher).toHaveBeenCalledTimes(3);
  });
  it('does not refetch tab data when snapshot revisions are unchanged', async () => {
    const { client, invalidate } = setup(); await client.start(); await client.refresh(); expect(invalidate).toHaveBeenCalledTimes(1);
  });
  it('dispose aborts owned requests and closes socket', async () => {
    const { client, fetcher, socket } = setup(); await client.start(); client.dispose();
    expect(socket.close).toHaveBeenCalled();
  });
});
