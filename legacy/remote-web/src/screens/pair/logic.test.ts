import { describe, expect, it, vi } from 'vitest';
import { RemoteClient } from '../../client';
import idle from '../../../fixtures/v1/snapshots/idle.json';
import { deferred } from '../../components/testing';
import { extractCode, PairController, requestPair, takePairToken, tokenFromHash, type PairBody, type PairResult } from './logic';

function setup(result: PairResult | ((body: PairBody) => Promise<PairResult>) = 'invalid', session = false) {
  const request = vi.fn(typeof result === 'function' ? result : async () => result);
  const connect = vi.fn(async () => session);
  return { controller: new PairController({ request, connect, checkSession: async () => session ? "valid" : "unauthorized" }), request, connect };
}

describe('code', () => {
  it.each([['47 29', '4729'], ['1234567', '123456'], ['Код: 123 456', '123456'], ['123-456', '123456'], ['абв', ''], ['2 минуты, код 654321.', '654321']])('reads %j', (text, code) => {
    expect(extractCode(text)).toBe(code);
  });
  it('does not send an incomplete code', async () => {
    const { controller, request } = setup();
    controller.setCode('12345'); await controller.submit();
    expect(request).not.toHaveBeenCalled(); expect(controller.state.message).toBe('incomplete');
    controller.setCode('123456'); expect(controller.state.message).toBeNull();
  });
  it('connects on success and sends once on a double tap', async () => {
    const answer = deferred<PairResult>();
    const { controller, request, connect } = setup(() => answer.promise);
    controller.setCode('123456');
    const first = controller.submit(); void controller.submit();
    controller.setCode('000000'); // Locked while pending.
    answer.resolve('ok'); await first;
    expect(request).toHaveBeenCalledExactlyOnceWith({ code: '123456' });
    expect(connect).toHaveBeenCalledOnce();
    expect(controller.state).toEqual({ code: '', pending: false, byQr: false, message: null });
  });
  it('clears the cells on a wrong code and reports a new TV code after the eighth', async () => {
    const { controller } = setup();
    const messages = [];
    for (let attempt = 1; attempt <= 9; attempt++) {
      controller.setCode('000000'); await controller.submit();
      expect(controller.state.code).toBe(''); messages.push(controller.state.message);
    }
    expect(messages).toEqual([...Array(7).fill('wrong'), 'rotated', 'wrong']);
  });
  it('treats a rate limit as a new code and keeps the digits when the TV is out of reach', async () => {
    const limited = setup('limited').controller; limited.setCode('111111'); await limited.submit();
    expect(limited.state).toMatchObject({ code: '', message: 'rotated' });
    const offline = setup('offline').controller; offline.setCode('111111'); await offline.submit();
    expect(offline.state).toMatchObject({ code: '111111', message: 'offline' });
  });
});

describe('QR token', () => {
  it('checks state with cookie before pairing on repeated QR entry', async () => {
    const fetcher = vi.fn<typeof fetch>(async () => new Response(JSON.stringify(idle), { headers: { "X-CSRF-Token": crypto.randomUUID() } }));
    const client = new RemoteClient({ fetch: fetcher, baseUrl: 'http://tv.local',
      socket: () => ({ onopen: null, onclose: null, onmessage: null, onerror: null, close: vi.fn() }) });
    const request = vi.fn((body: PairBody) => requestPair(body, fetcher));
    const controller = new PairController({ request, connect: async () => false,
      checkSession: async () => { await client.start(); return client.state.status === 'connected' ? 'valid' : 'unauthorized'; } });
    try {
      await controller.submitToken('token');
      await controller.submitToken('token');
      expect(request).not.toHaveBeenCalled();
      expect(fetcher).toHaveBeenCalledTimes(2);
      expect(fetcher).toHaveBeenCalledWith('http://tv.local/api/state', expect.objectContaining({ credentials: 'same-origin' }));
    } finally { client.dispose(); }
  });

  it('is read from the fragment and removed from history at once', () => {
    expect(tokenFromHash('#pair=ab%2Bc')).toBe('ab+c');
    for (const hash of ['', '#', '#pair=', '#other=1', '#pair=%E0%A4%A']) expect(tokenFromHash(hash)).toBeNull();
    const history = { state: { a: 1 }, replaceState: vi.fn() };
    expect(takePairToken({ hash: '#pair=t', pathname: '/search', search: '' }, history)).toBe('t');
    expect(history.replaceState).toHaveBeenCalledWith({ a: 1 }, '', '/search');
    history.replaceState.mockClear();
    expect(takePairToken({ hash: '', pathname: '/', search: '' }, history)).toBeNull();
    expect(history.replaceState).not.toHaveBeenCalled();
  });
  it.each([['ok', null], ['invalid', 'qr'], ['limited', 'qr'], ['offline', 'offline']] as const)('%s: connects and reports %s', async (result, message) => {
    const { controller, request, connect } = setup(result);
    const done = controller.submitToken('token');
    expect(controller.state.byQr).toBe(true);
    await done;
    expect(request).toHaveBeenCalledWith({ token: 'token' });
    expect(connect).toHaveBeenCalledOnce();
    expect(controller.state).toMatchObject({ byQr: false, pending: false, message });
  });
  it('does not pair when an earlier session is still valid', async () => {
    const { controller, request, connect } = setup('invalid', true);
    await controller.submitToken('stale');
    expect(request).not.toHaveBeenCalled();
    expect(connect).not.toHaveBeenCalled();
    expect(controller.state.message).toBeNull();
  });
});

it('does not spend a QR token when the session check is offline', async () => {
  const request = vi.fn();
  const controller = new PairController({ request, connect: vi.fn(), checkSession: async () => 'offline' });
  await controller.submitToken('token');
  expect(request).not.toHaveBeenCalled();
  expect(controller.state).toMatchObject({ pending: false, byQr: false, message: 'offline' });
});

describe('POST /api/pair', () => {
  const answer = (status: number, body: unknown = {}) => vi.fn<typeof fetch>(async () => new Response(JSON.stringify(body), { status }));
  it('posts JSON without a CSRF header', async () => {
    const fetcher = answer(200);
    expect(await requestPair({ code: '123456' }, fetcher)).toBe('ok');
    expect(fetcher).toHaveBeenCalledWith('/api/pair', expect.objectContaining({ method: 'POST', credentials: 'same-origin', body: '{"code":"123456"}', headers: { 'Content-Type': 'application/json' } }));
  });
  it.each([[401, 'UNAUTHORIZED', 'invalid'], [400, 'BAD_REQUEST', 'invalid'], [429, 'RATE_LIMITED', 'limited'], [400, 'RATE_LIMITED', 'limited'], [500, 'INTERNAL', 'offline']])('%i %s is %s', async (status, code, result) => {
    expect(await requestPair({ code: '1' }, answer(status, { id: null, error: { code, message: code } }))).toBe(result);
  });
  it('is offline on a network error or a silent TV', async () => {
    expect(await requestPair({ token: 't' }, async () => { throw new TypeError('x'); })).toBe('offline');
    const silent: typeof fetch = (_, init) => new Promise((_, reject) => init!.signal!.addEventListener('abort', () => reject(init!.signal!.reason)));
    expect(await requestPair({ token: 't' }, silent, 5)).toBe('offline');
  });
});
