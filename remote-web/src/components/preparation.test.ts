import { afterEach, describe, expect, it, vi } from 'vitest';
import idle from '../../fixtures/v1/snapshots/idle.json';
import type { CommandType, Operation, StateSnapshot } from '../protocol/v1';
import { createApi } from './api';
import { PreparationController, PREPARATION_POLL_MS, stageOf } from './preparation';

const running = (stage: string, operationId = 'op'): Operation => ({ operationId, state: 'running', progress: { stage } });
const done = (extra: Partial<Operation> = {}): Operation => ({ operationId: 'op', state: 'succeeded', progress: { stage: 'player' }, result: { commandType: 'play.auto', result: { sessionId: 's' } }, ...extra });
function tracker(answers: (Operation | Error)[] = []) {
  const operation = vi.fn(async () => { const next = answers.length > 1 ? answers.shift()! : answers[0]; if (next instanceof Error) throw next; return next; });
  const controller = new PreparationController({ operation, gone: error => (error as Error).message === 'gone' }, ms => new Promise(wake => setTimeout(wake, ms)));
  return { controller, operation };
}
afterEach(() => vi.useRealTimers());
const step = () => vi.advanceTimersByTimeAsync(PREPARATION_POLL_MS);

describe('the preparation of a launch', () => {
  it('follows the stages of an accepted play to the picture', async () => {
    vi.useFakeTimers();
    const { controller } = tracker([running('metadata'), running('buffering'), done()]);
    const stop = controller.subscribe(() => {});
    controller.accept('op');
    expect(controller.state).toMatchObject({ phase: 'running', stage: 'picking' });
    await vi.advanceTimersByTimeAsync(0); expect(controller.state.stage).toBe('metadata');
    await step(); expect(controller.state.stage).toBe('buffering');
    await step(); expect(controller.state.phase).toBe('idle');
    stop();
  });
  it('asks the TV only while a screen shows it', async () => {
    vi.useFakeTimers();
    const { controller, operation } = tracker([running('picking')]);
    controller.accept('op'); await step(); await step();
    expect(operation).not.toHaveBeenCalled();
    const stop = controller.subscribe(() => {}); await vi.advanceTimersByTimeAsync(0);
    expect(operation).toHaveBeenCalledTimes(1);
    stop(); await step(); await step();
    expect(operation).toHaveBeenCalledTimes(1);
  });
  it('shows why a launch failed until it is dismissed', () => {
    const { controller } = tracker();
    controller.accept('op');
    controller.apply({ operationId: 'op', state: 'failed', error: { code: 'TIMEOUT', message: 'x' } });
    expect(controller.state).toMatchObject({ phase: 'failed', error: { code: 'TIMEOUT' } });
    controller.dismiss(); expect(controller.state.phase).toBe('idle');
  });
  it.each(['manual', 'external'])('tells that the TV took over (%s)', stage => {
    const { controller } = tracker();
    controller.accept('op');
    controller.apply({ operationId: 'op', state: 'succeeded', progress: { stage } });
    expect(controller.state.phase).toBe(stage);
    controller.playing(); expect(controller.state.phase).toBe('idle');
  });
  it('ignores other operations, for instance a release search', () => {
    const { controller } = tracker();
    controller.apply(running('searching', 'search'));
    expect(controller.state.phase).toBe('idle');
    controller.accept('op');
    controller.apply({ operationId: 'search', state: 'failed' });
    expect(controller.state.phase).toBe('running');
    controller.apply(running('searching'));
    expect(controller.state.stage).toBe('picking');
  });
  it('picks up a running preparation of the snapshot and never revives a finished one', () => {
    const { controller } = tracker();
    controller.adopt(running('buffering'));
    expect(controller.state).toMatchObject({ phase: 'running', stage: 'buffering' });
    controller.apply(done());
    // The old snapshot still names the operation.
    controller.adopt(running('buffering'));
    expect(controller.state.phase).toBe('idle');
  });
  it('stays silent about a failure it never saw running', () => {
    const { controller } = tracker();
    controller.adopt({ operationId: 'old', state: 'failed', error: { code: 'INTERNAL', message: '' } });
    expect(controller.state.phase).toBe('idle');
  });
  it('drops an operation the TV no longer knows, and waits through a lost link', async () => {
    vi.useFakeTimers();
    const { controller, operation } = tracker([new Error('offline'), new Error('gone')]);
    const stop = controller.subscribe(() => {});
    controller.accept('op'); await vi.advanceTimersByTimeAsync(0);
    expect(controller.state.phase).toBe('running');
    await step(); expect(controller.state.phase).toBe('idle');
    await step(); expect(operation).toHaveBeenCalledTimes(2);
    stop();
  });
  it('names the steps', () => {
    expect(stageOf('queued', 'buffering')).toBe('picking');
    expect(stageOf('unheard', 'metadata')).toBe('metadata');
  });
});

describe('accepted operations', () => {
  it('are announced by the API once', async () => {
    const accepted = vi.fn();
    const state = { snapshot: structuredClone(idle) as unknown as StateSnapshot };
    const api = createApi({
      state, operation: async () => done(), refresh: async () => {},
      command: (async (type: CommandType) => type === 'play.auto' ? { id: '1', operationId: 'op' } : { id: '2', result: {} }) as never,
    }, undefined, undefined, accepted);
    await api.send('play.auto', { mediaKey: 'tmdb:movie:1' });
    await api.send('favorite.toggle', { mediaKey: 'tmdb:movie:1' });
    expect(accepted.mock.calls).toEqual([['play.auto', 'op']]);
  });
});
