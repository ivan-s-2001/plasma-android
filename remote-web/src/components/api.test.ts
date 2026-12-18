import { describe, expect, it, vi } from 'vitest';
import { RemoteRequestError, RequestTimeout } from '../client';
import idle from '../../fixtures/v1/snapshots/idle.json';
import running from '../../fixtures/v1/operations/running.json';
import succeeded from '../../fixtures/v1/operations/succeeded.json';
import failed from '../../fixtures/v1/operations/failed.json';
import cancelled from '../../fixtures/v1/operations/cancelled.json';
import type { Operation, StateSnapshot } from '../protocol/v1';
import { createApi, OPERATION_LIMIT_MS, POLL_MS, type Transport } from './api';

function setup(outcome: object = { id: 'x', operationId: 'op' }) {
  const transport = {
    state: { snapshot: idle as unknown as StateSnapshot },
    command: vi.fn(async () => outcome as never),
    operation: vi.fn<(id: string) => Promise<Operation>>(),
    refresh: vi.fn(async () => {}),
  } satisfies Transport;
  return { transport, api: createApi(transport, async () => {}) };
}
const search = { mediaKey: 'tmdb:movie:1' };

describe('commands', () => {
  it('sends the current profile revision with every command', async () => {
    const { api, transport } = setup({ id: 'x', result: { items: [] } });
    await api.run('releases.search', search);
    expect(transport.command).toHaveBeenCalledWith('releases.search', search, { expectedProfileRevision: idle.profile.revision });
  });
  it('polls an operation to its result and reports progress', async () => {
    const { api, transport } = setup();
    transport.operation.mockResolvedValueOnce(running as Operation).mockRejectedValueOnce(new TypeError('offline')).mockResolvedValueOnce(succeeded as unknown as Operation);
    const progress = vi.fn();
    expect(await api.run('releases.search', search, { onProgress: progress })).toEqual(succeeded.result.result);
    expect(progress).toHaveBeenCalledWith(running.progress);
    expect(transport.operation).toHaveBeenCalledTimes(3);
  });
  it('send returns as soon as the TV accepts the operation', async () => {
    const { api, transport } = setup();
    expect(await api.send('play.auto', search)).toEqual({ operationId: 'op' });
    expect(transport.operation).not.toHaveBeenCalled();
  });
  it.each([[failed, 'TIMEOUT'], [cancelled, 'CANCELLED']])('maps a %o operation', async (operation, code) => {
    const { api, transport } = setup();
    transport.operation.mockResolvedValue(operation as Operation);
    await expect(api.run('releases.search', search)).rejects.toMatchObject({ code });
  });
  it('gives up after repeated network failures and on an unknown operation', async () => {
    const { api, transport } = setup();
    transport.operation.mockRejectedValue(new TypeError('offline'));
    await expect(api.run('releases.search', search)).rejects.toMatchObject({ code: 'OFFLINE' });
    expect(transport.operation).toHaveBeenCalledTimes(5);
    transport.operation.mockRejectedValue(new RemoteRequestError(404, null, { code: 'NOT_FOUND', message: 'gone' }));
    await expect(api.run('releases.search', search)).rejects.toMatchObject({ code: 'NOT_FOUND' });
  });
  describe('the 150 s operation limit is wall time', () => {
    /** Every status request takes `slow` ms of the fake clock, but never more than its budget. */
    function slowly(slow: number, answer: (budget: number) => Promise<Operation> = async () => running as Operation) {
      let time = 0;
      const { transport } = setup();
      const budgets: number[] = [];
      transport.operation.mockImplementation((async (_id: string, budget: number) => { budgets.push(budget); time += Math.min(slow, budget); return answer(budget); }) as never);
      const api = createApi(transport, async ms => { time += ms; }, () => time);
      return { api, budgets, elapsed: () => time };
    }
    it('counts the time spent waiting for slow running answers', async () => {
      const { api, budgets, elapsed } = slowly(9_000);
      await expect(api.run('releases.search', search)).rejects.toMatchObject({ code: 'TIMEOUT' });
      expect(elapsed()).toBe(OPERATION_LIMIT_MS);
      expect(budgets).toHaveLength(Math.ceil(OPERATION_LIMIT_MS / (9_000 + POLL_MS)));
      // Each request gets only what is left.
      expect(budgets[0]).toBe(OPERATION_LIMIT_MS);
      expect(budgets.at(-1)).toBe(OPERATION_LIMIT_MS % (9_000 + POLL_MS) || 9_000 + POLL_MS);
    });
    it('reports a request cut off by the limit as a timeout, not as a lost TV', async () => {
      const { api, elapsed } = slowly(OPERATION_LIMIT_MS, async () => { throw new RequestTimeout(); });
      await expect(api.run('releases.search', search)).rejects.toMatchObject({ code: 'TIMEOUT' });
      expect(elapsed()).toBe(OPERATION_LIMIT_MS);
    });
    it('still takes a result that arrives with the last request', async () => {
      const { api } = slowly(OPERATION_LIMIT_MS, async () => succeeded as unknown as Operation);
      await expect(api.run('releases.search', search)).resolves.toEqual(succeeded.result.result);
    });
    it('stops between slow answers once nobody waits', async () => {
      const { api, budgets } = slowly(9_000);
      await expect(api.run('releases.search', search, { alive: () => budgets.length < 2 })).rejects.toMatchObject({ code: 'CANCELLED' });
      expect(budgets).toHaveLength(2);
    });
  });
  it('stops polling once nobody owns the result, and rejects a foreign result', async () => {
    const { api, transport } = setup();
    transport.operation.mockResolvedValue(running as Operation);
    let polls = 0;
    await expect(api.run('releases.search', search, { alive: () => ++polls < 3 })).rejects.toMatchObject({ code: 'CANCELLED' });
    expect(transport.operation).toHaveBeenCalledTimes(2);
    transport.operation.mockResolvedValue(succeeded as unknown as Operation);
    await expect(api.run('releases.files', { ...search, releaseId: 'r', sourceId: 's' })).rejects.toMatchObject({ code: 'INTERNAL' });
  });
  it('reloads the snapshot on a stale profile and hides messages that repeat the code', async () => {
    const { api, transport } = setup({ id: 'x', error: { code: 'PROFILE_CHANGED', message: 'PROFILE_CHANGED' } });
    await expect(api.run('releases.search', search)).rejects.toMatchObject({ code: 'PROFILE_CHANGED', detail: undefined });
    expect(transport.refresh).toHaveBeenCalledOnce();
  });
  it('does not show a bare HTTP status as a reason', async () => {
    const { api } = setup({ id: null, error: { code: 'INTERNAL', message: 'HTTP_503' } });
    await expect(api.send('play.auto', search)).rejects.toMatchObject({ code: 'INTERNAL', detail: undefined });
  });
  it.each([[new TypeError('x'), 'OFFLINE'], [new RequestTimeout(), 'TIMEOUT'], [new DOMException('disposed', 'AbortError'), 'CANCELLED']])('maps a thrown %s', async (error, code) => {
    const { api, transport } = setup();
    transport.command.mockRejectedValue(error);
    await expect(api.send('play.auto', search)).rejects.toMatchObject({ code });
  });
});
