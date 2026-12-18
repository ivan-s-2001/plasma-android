import { describe, expect, it } from 'vitest';
import { CommandFailure } from '../../components/api';
import { fakeApi, tick } from '../../components/testing';
import { AddServerController } from './add';

const listed = (servers: { id: string }[], sourceId: string | null = null) => ({ servers, sourceId });
const own = (id: string, extra: object = {}) => ({ id, name: id, url: `https://${id}/`, serverType: 'JACRED', builtin: false, enabled: true, position: 0, keyStatus: { set: false }, ...extra });
const baseline = listed([{ id: 'builtin.a', name: 'builtin.a', url: 'https://builtin.a/', serverType: 'JACRED', builtin: true, enabled: true, position: 0, keyStatus: { set: false } }], null);
const added = (id: string) => listed([own(id, { position: 0 }), { id: 'builtin.a', name: 'builtin.a', url: 'https://builtin.a/', serverType: 'JACRED', builtin: true, enabled: true, position: 1, keyStatus: { set: false } }], null);

describe('add server', () => {
  it('refuses an empty address without sending anything', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    await controller.save();
    expect(calls).toHaveLength(0);
    expect(controller.state.problem).toBe('errRequired');
  });
  it('refuses an address with user info before the TV ever sees it', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://user:pass@bad.example/' });
    await controller.save();
    expect(calls).toHaveLength(0);
    expect(controller.state.problem).toBe('errRejected');
  });
  it('saves a JacRed server with the address and type the TV requires', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.save();
    expect(calls[0].type).toBe('search.servers.list');
    calls[0].answer.resolve(baseline); await tick();
    expect(calls[1]).toMatchObject({ type: 'search.servers.add', args: { url: 'https://my-jacred.example/', serverType: 'JACRED' } });
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(controller.state.saved?.id).toBe('own.new');
    expect(controller.state.saving).toBe(false);
  });
  it('sends the optional name when one is typed', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/', name: 'Мой сервер' });
    void controller.save();
    calls[0].answer.resolve(baseline); await tick();
    expect(calls[1].args.name).toBe('Мой сервер');
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(controller.state.saved?.id).toBe('own.new');
  });
  it('stores a Jackett key only after the server exists, under its own id', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACKETT', url: 'http://192.0.2.10:9117', key: 'fixture' });
    void controller.save();
    calls[0].answer.resolve(baseline); await tick();
    expect(calls[1]).toMatchObject({ type: 'search.servers.add', args: { url: 'http://192.0.2.10:9117', serverType: 'JACKETT' } });
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(calls[2]).toMatchObject({ type: 'secret.set', args: { key: 'search.server.own.new.apiKey', value: 'fixture' } });
    calls[2].answer.resolve({ status: { set: true } }); await tick();
    expect(controller.state.saved?.id).toBe('own.new');
    expect(controller.state.key).toBe('');
  });
  it('clears the key from state after check persists it and reset opens a fresh draft', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACKETT', url: 'http://192.0.2.10:9117', key: 'fixture', name: 'Пользовательский сервер Jackett' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.resolve({ status: { set: true } }); await tick();
    expect(controller.state.key).toBe('');
    calls[3].answer.resolve({ status: 'connected', reason: 'ok' }); await tick();
    expect(controller.state.saved?.id).toBe('own.new');
    expect(controller.state.key).toBe('');
    controller.reset();
    expect(controller.state).toMatchObject({ serverType: 'JACRED', url: '', key: '', name: '', saved: null, test: null, failure: null, testFailure: null, problem: null });
  });
  it('keeps the key out of the queue for JacRed', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/', key: 'fixture' });
    void controller.save();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(calls).toHaveLength(2); // no secret.set for JacRed
  });
  it('rolls back the added server when storing its key fails so retrying does not duplicate it', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACKETT', url: 'http://192.0.2.10:9117', key: 'too-long' });
    void controller.save();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(calls[2].type).toBe('secret.set');
    calls[2].answer.reject(new CommandFailure('BAD_REQUEST')); await tick();
    expect(calls[3]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[3].answer.resolve(baseline); await tick();
    expect(controller.state.failure?.code).toBe('BAD_REQUEST');
    expect(controller.state.saved).toBeNull();
    expect(controller.state.saving).toBe(false);
  });
  it('shows the refusal when the TV rejects the address', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.save();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.reject(new CommandFailure('BAD_REQUEST')); await tick();
    expect(controller.state.failure?.code).toBe('BAD_REQUEST');
    expect(controller.state.saved).toBeNull();
  });
  it('checks the saved server and keeps the result on the screen', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    expect(calls[1].type).toBe('search.servers.add');
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(calls[2]).toMatchObject({ type: 'settings.test', args: { target: 'search', sourceId: 'own.new' } });
    calls[2].answer.resolve({ status: 'connected', reason: 'ok' }); await tick();
    expect(controller.state.test).toMatchObject({ status: 'connected', reason: 'ok' });
    expect(controller.state.checking).toBe(false);
  });
  it('turns the server off when the check fails, like the TV dialog would', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://dead.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.resolve({ status: 'unreachable', reason: 'unreachable' }); await tick();
    expect(calls[3]).toMatchObject({ type: 'search.servers.update', args: { id: 'own.new', enabled: false } });
    calls[3].answer.resolve(listed([own('own.new', { enabled: false })], null)); await tick();
    expect(controller.state.test).toMatchObject({ status: 'unreachable', reason: 'unreachable' });
    expect(controller.state.saved?.enabled).toBe(false);
  });
  it('rolls back the server when the TV does not answer the check so no enabled server is left behind', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.reject(new CommandFailure('TIMEOUT')); await tick();
    expect(calls[3]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[3].answer.resolve(baseline); await tick();
    expect(controller.state.testFailure?.code).toBe('TIMEOUT');
    expect(controller.state.saved).toBeNull();
    expect(controller.state.checking).toBe(false);
  });
  it('locks the form when the rollback itself fails, so a retry cannot duplicate the record', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.reject(new CommandFailure('TIMEOUT')); await tick();
    expect(calls[3]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[3].answer.reject(new CommandFailure('OFFLINE')); await tick();
    // The record's outcome is unknown: the form stays locked and a retry sends nothing.
    expect(controller.state.unknown).toMatchObject({ id: 'own.new' });
    expect(controller.state.testFailure?.code).toBe('TIMEOUT');
    controller.edit({ url: 'https://other.example/' });
    await controller.save();
    await controller.check();
    expect(calls).toHaveLength(4);
    // Leaving the screen keeps the unknown record: re-entering cannot add again either.
    controller.reset();
    expect(controller.state.unknown).toMatchObject({ id: 'own.new' });
    controller.edit({ url: 'https://other.example/' });
    await controller.save();
    expect(calls).toHaveLength(4);
  });
  it('marks the record unknown when a key store failure cannot be rolled back', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACKETT', url: 'http://192.0.2.10:9117', key: 'too-long' });
    void controller.save();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(calls[2].type).toBe('secret.set');
    calls[2].answer.reject(new CommandFailure('BAD_REQUEST')); await tick();
    expect(calls[3]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[3].answer.reject(new CommandFailure('OFFLINE')); await tick();
    expect(controller.state.unknown).toMatchObject({ id: 'own.new' });
    expect(controller.state.failure?.code).toBe('BAD_REQUEST');
    await controller.save();
    expect(calls).toHaveLength(4);
  });
  it('confirms the unknown record on the TV and removes it when it is still there', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.reject(new CommandFailure('TIMEOUT')); await tick();
    calls[3].answer.reject(new CommandFailure('OFFLINE')); await tick();
    expect(controller.state.unknown).toMatchObject({ id: 'own.new' });
    void controller.resolveUnknown();
    expect(calls[4]).toMatchObject({ type: 'search.servers.list' });
    calls[4].answer.resolve(added('own.new')); await tick();
    expect(calls[5]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    expect(calls[5].confirmed).toBe(true);
    calls[5].answer.resolve(baseline); await tick();
    expect(controller.state.unknown).toBeNull();
    // The draft is usable again after the record is confirmed gone.
    controller.edit({ url: 'https://fresh.example/' });
    void controller.save();
    expect(calls[6].type).toBe('search.servers.list');
    calls[6].answer.resolve(baseline); await tick();
    expect(calls[7].type).toBe('search.servers.add');
    calls[7].answer.resolve(added('own.fresh')); await tick();
    expect(controller.state.saved?.id).toBe('own.fresh');
  });
  it('clears the unknown record when the TV reports it already gone', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.reject(new CommandFailure('TIMEOUT')); await tick();
    calls[3].answer.reject(new CommandFailure('OFFLINE')); await tick();
    void controller.resolveUnknown();
    expect(calls[4].type).toBe('search.servers.list');
    calls[4].answer.resolve(baseline); await tick();
    expect(calls).toHaveLength(5); // nothing to remove: the record is already gone
    expect(controller.state.unknown).toBeNull();
    expect(controller.state.resolving).toBe(false);
  });
  it('keeps a fresh draft free of the check completion of the previous screen', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    // The person left while the check was in flight; opening the screen again gives a fresh draft.
    controller.reset();
    expect(controller.state).toMatchObject({ checking: false, test: null, saved: null, url: '' });
    // The old check answers late: none of it may touch the fresh draft.
    calls[2].answer.resolve({ status: 'connected', reason: 'ok' }); await tick();
    expect(controller.state.test).toBeNull();
    expect(controller.state.saved).toBeNull();
    expect(controller.state.checking).toBe(false);
    // The fresh draft is still usable.
    controller.edit({ url: 'https://fresh.example/' });
    void controller.save();
    expect(calls[3].type).toBe('search.servers.list');
    calls[3].answer.resolve(baseline); await tick();
    expect(calls[4].type).toBe('search.servers.add');
    calls[4].answer.resolve(added('own.fresh')); await tick();
    expect(controller.state.saved?.id).toBe('own.fresh');
  });
  it('does not mark a fresh draft saved when an older save finishes after leaving', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://my-jacred.example/' });
    const saving = controller.save();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new'));
    controller.reset(); // the person left while the save was in flight
    expect(await saving).toBe(false);
    expect(controller.state.saved).toBeNull();
    expect(controller.state.saving).toBe(false);
  });
  it('asks for the key again when a rollback removed a stored key, so a retry cannot save without it', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACKETT', url: 'http://192.0.2.10:9117', key: 'fixture' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    expect(calls[2]).toMatchObject({ type: 'secret.set', args: { key: 'search.server.own.new.apiKey', value: 'fixture' } });
    calls[2].answer.resolve({ status: { set: true } }); await tick();
    calls[3].answer.reject(new CommandFailure('TIMEOUT')); await tick();
    expect(calls[4]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[4].answer.resolve(baseline); await tick();
    // The server and its key are gone; the form must ask for the key again before any retry.
    expect(controller.state.key).toBe('');
    expect(controller.state.keyLost).toBe(true);
    expect(controller.state.testFailure?.code).toBe('TIMEOUT');
    await controller.save();
    await controller.check();
    expect(calls).toHaveLength(5); // nothing is sent while the key is missing
    // Typing the key answers the request; the retry stores it under the new record.
    controller.edit({ key: 'fixture-2' });
    expect(controller.state.keyLost).toBe(false);
    void controller.save();
    expect(calls[5].type).toBe('search.servers.list');
    calls[5].answer.resolve(baseline); await tick();
    expect(calls[6]).toMatchObject({ type: 'search.servers.add', args: { url: 'http://192.0.2.10:9117', serverType: 'JACKETT' } });
    calls[6].answer.resolve(added('own.new2')); await tick();
    expect(calls[7]).toMatchObject({ type: 'secret.set', args: { key: 'search.server.own.new2.apiKey', value: 'fixture-2' } });
    calls[7].answer.resolve({ status: { set: true } }); await tick();
    expect(controller.state.saved?.id).toBe('own.new2');
  });
  it('asks for the key again when disabling a failed server fails and the rollback removes the key', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACKETT', url: 'http://192.0.2.10:9117', key: 'fixture' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.resolve({ status: { set: true } }); await tick();
    calls[3].answer.resolve({ status: 'unreachable', reason: 'unreachable' }); await tick();
    expect(calls[4]).toMatchObject({ type: 'search.servers.update', args: { id: 'own.new', enabled: false } });
    calls[4].answer.reject(new CommandFailure('INTERNAL')); await tick();
    expect(calls[5]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[5].answer.resolve(baseline); await tick();
    expect(controller.state.keyLost).toBe(true);
    expect(controller.state.failure?.code).toBe('INTERNAL');
    await controller.save();
    expect(calls).toHaveLength(6); // the retry is refused while the key is missing
  });
  it('rolls back if disabling a failed server fails so saved is never left enabled on error', async () => {
    const { api, calls } = fakeApi();
    const controller = new AddServerController(api);
    controller.edit({ serverType: 'JACRED', url: 'https://dead.example/' });
    void controller.check();
    calls[0].answer.resolve(baseline); await tick();
    calls[1].answer.resolve(added('own.new')); await tick();
    calls[2].answer.resolve({ status: 'unreachable', reason: 'unreachable' }); await tick();
    expect(calls[3]).toMatchObject({ type: 'search.servers.update', args: { id: 'own.new', enabled: false } });
    // Before update finishes, saved must not be marked saved-disabled yet.
    expect(controller.state.saved).toBeNull();
    calls[3].answer.reject(new CommandFailure('INTERNAL')); await tick();
    expect(calls[4]).toMatchObject({ type: 'search.servers.remove', args: { id: 'own.new' } });
    calls[4].answer.resolve(baseline); await tick();
    expect(controller.state.failure?.code).toBe('INTERNAL');
    expect(controller.state.saved).toBeNull();
    expect(controller.state.checking).toBe(false);
  });
});
