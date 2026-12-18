import { afterEach, expect, it, vi } from 'vitest';
import idle from '../../fixtures/v1/snapshots/idle.json';
import { RemoteClient, RequestTimeout } from '../client';

afterEach(() => vi.useRealTimers());
/** The TV waits up to 60 s for TMDB; the phone must not give up earlier. */
it.each(['catalog.search', 'catalog.browse', 'catalog.details', 'catalog.season', 'catalog.genres'] as const)('%s waits longer than the TV network timeout', async type => {
  vi.useFakeTimers();
  const never = vi.fn<typeof fetch>(() => new Promise(() => {}));
  const client = new RemoteClient({ fetch: never, baseUrl: 'http://tv.local' });
  let failure: unknown;
  void client.command(type, {} as never).catch(error => { failure = error; });
  await vi.advanceTimersByTimeAsync(60_000);
  expect(failure).toBeUndefined();
  await vi.advanceTimersByTimeAsync(10_001);
  expect(failure).toBeInstanceOf(RequestTimeout);
  client.dispose();
});

/** The status request itself is aborted when the operation's remaining time runs out. */
it.each([[3_000, 1], [15_000, 2]])('an operation request with %i ms left is aborted then, retry included', async (budget, attempts) => {
  vi.useFakeTimers();
  const signals: AbortSignal[] = [];
  const fetcher = vi.fn<typeof fetch>((input, init) => String(input).endsWith('/api/state')
    ? Promise.resolve(new Response(JSON.stringify(idle), { headers: { 'X-CSRF-Token': 't' } }))
    : (signals.push(init!.signal!), new Promise(() => {})));
  const socket = () => ({ onopen: null, onclose: null, onmessage: null, onerror: null, close() {} });
  const client = new RemoteClient({ fetch: fetcher, socket, baseUrl: 'http://tv.local', socketTimeoutMs: 600_000 });
  await client.start();
  let failure: unknown;
  void client.operation('op', budget).catch(error => { failure = error; });
  await vi.advanceTimersByTimeAsync(budget - 1);
  expect(failure).toBeUndefined();
  await vi.advanceTimersByTimeAsync(2);
  expect(failure).toBeInstanceOf(RequestTimeout);
  expect(signals).toHaveLength(attempts);
  expect(signals.every(signal => signal.aborted)).toBe(true);
  client.dispose();
});
