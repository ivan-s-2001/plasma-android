import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, tick } from '../../components/testing';
import type { SearchServerView } from '../../protocol/v1';
import { SearchServersController } from './logic';

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

const server = (id: string, extra: Partial<SearchServerView> = {}): SearchServerView =>
  ({ id, name: id, url: `https://${id}/`, serverType: 'JACRED', builtin: id.startsWith('builtin'), enabled: true, position: 0, keyStatus: { set: false }, ...extra });
const listed = (servers: SearchServerView[], sourceId: string | null = null) => ({ servers, sourceId });
const check = (extra: object = {}) => ({ status: 'connected', reason: 'ok', version: 'Jackett 0.22', latencyMs: 210, ...extra });

describe('search servers', () => {
  it('loads the queue and the pinned source from the TV', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start();
    expect(calls[0].type).toBe('search.servers.list');
    calls[0].answer.resolve(listed([server('builtin.a'), server('own.b', { position: 1 })], 'own.b')); await tick();
    expect(controller.state.servers.map(item => item.id)).toEqual(['builtin.a', 'own.b']);
    expect(controller.state.sourceId).toBe('own.b');
    expect(controller.state.loading).toBe(false);
  });
  it('keeps the old list when the TV does not answer, and retries', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a')])); await tick();
    void controller.load(); calls[1].answer.reject(new CommandFailure('OFFLINE')); await tick();
    expect(controller.state.servers).toHaveLength(1);
    expect(controller.state.failure?.code).toBe('OFFLINE');
    void controller.load(); calls[2].answer.resolve(listed([server('builtin.a'), server('own.c')])); await tick();
    expect(controller.state.failure).toBeNull();
    expect(controller.state.servers).toHaveLength(2);
  });
  it('turns a server on and off without losing the rest of the queue', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a'), server('own.b')])); await tick();
    const own = controller.state.servers[1];
    void controller.setEnabled(own, false);
    expect(calls[1]).toMatchObject({ type: 'search.servers.update', args: { id: 'own.b', enabled: false } });
    calls[1].answer.resolve(listed([server('builtin.a'), server('own.b', { enabled: false })])); await tick();
    expect(controller.state.servers[1].enabled).toBe(false);
    expect(controller.state.busy).toBe(false);
  });
  it('moves a server up and down with the full order the TV requires', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('a'), server('b'), server('c')])); await tick();
    void controller.move(controller.state.servers[2], -1);
    expect(calls[1]).toMatchObject({ type: 'search.servers.reorder', args: { order: ['a', 'c', 'b'] } });
    calls[1].answer.resolve(listed([server('a'), server('c'), server('b')])); await tick();
    void controller.move(controller.state.servers[0], 2);
    expect(calls[2].args.order).toEqual(['c', 'b', 'a']);
    void controller.move(controller.state.servers[0], -1); // already first: nothing is sent
    expect(calls).toHaveLength(3); // list, two reorders, no third
  });
  it('removes only after the confirmation and applies the new queue', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a'), server('own.b')])); await tick();
    void controller.remove(controller.state.servers[1]);
    expect(calls[1]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.b' } });
    expect(calls[1].confirmed).toBe(true);
    calls[1].answer.resolve(listed([server('builtin.a')])); await tick();
    expect(controller.state.servers.map(item => item.id)).toEqual(['builtin.a']);
  });
  it('reports a removal the TV refused without changing the list', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a')])); await tick();
    void controller.remove(controller.state.servers[0]);
    calls[1].answer.reject(new CommandFailure('BAD_REQUEST')); await tick();
    expect(controller.state.failure?.code).toBe('BAD_REQUEST');
    expect(controller.state.servers).toHaveLength(1);
  });
  it('selects Auto without an id and pins a server with one', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a'), server('builtin.b')])); await tick();
    void controller.select('builtin.b');
    expect(calls[1]).toMatchObject({ type: 'search.servers.select', args: { id: 'builtin.b' } });
    calls[1].answer.resolve(listed([server('builtin.a'), server('builtin.b')], 'builtin.b')); await tick();
    expect(controller.state.sourceId).toBe('builtin.b');
    void controller.select(null);
    expect(calls[2].args.id ?? null).toBeNull();
    calls[2].answer.resolve(listed([server('builtin.a'), server('builtin.b')], null)); await tick();
    expect(controller.state.sourceId).toBeNull();
  });
  it('checks one server through settings.test and keeps its reason', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a'), server('own.b', { serverType: 'JACKETT' })])); await tick();
    void controller.test(controller.state.servers[1]);
    expect(calls[1]).toMatchObject({ type: 'settings.test', args: { target: 'search', sourceId: 'own.b' } });
    calls[1].answer.resolve(check()); await tick();
    expect(controller.state.checks['own.b']).toMatchObject({ status: 'connected', reason: 'ok', latencyMs: 210 });
  });
  it('remembers a failed check per server and does not mix it with another', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a'), server('builtin.b')])); await tick();
    void controller.test(controller.state.servers[0]);
    calls[1].answer.reject(new CommandFailure('UNREACHABLE')); await tick();
    expect(controller.state.checkFailures['builtin.a']?.code).toBe('UNREACHABLE');
    expect(controller.state.checkFailures['builtin.b']).toBeUndefined();
  });
  it('checks all enabled servers one by one, skipping the disabled', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a'), server('own.b', { enabled: false }), server('builtin.c')])); await tick();
    void controller.checkAll();
    expect(calls[1]).toMatchObject({ type: 'settings.test', args: { target: 'search', sourceId: 'builtin.a' } });
    calls[1].answer.resolve(check()); await tick(2);
    expect(calls[2]).toMatchObject({ type: 'settings.test', args: { target: 'search', sourceId: 'builtin.c' } });
    calls[2].answer.resolve(check({ status: 'unreachable', reason: 'unreachable' })); await tick();
    expect(controller.state.checks['builtin.a']?.reason).toBe('ok');
    expect(controller.state.checks['builtin.c']?.reason).toBe('unreachable');
    expect(controller.state.checking).toBe(false);
  });
  it('does not check while the queue itself is broken', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.reject(new CommandFailure('OFFLINE')); await tick();
    void controller.checkAll();
    await tick();
    expect(calls).toHaveLength(1);
  });
  it('re-reads the queue when the TV reports a settings change while it is shown', async () => {
    const { api, calls } = fakeApi();
    const controller = new SearchServersController(api);
    controller.start(); calls[0].answer.resolve(listed([server('builtin.a')])); await tick();
    const stop = controller.subscribe(() => {});
    controller.invalidate(['settings']);
    await vi.advanceTimersByTimeAsync(400);
    expect(calls).toHaveLength(2);
    calls[1].answer.resolve(listed([server('builtin.a'), server('own.d')])); await tick();
    expect(controller.state.servers).toHaveLength(2);
    stop();
  });
});
