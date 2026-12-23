import { RemoteRequestError, RequestTimeout } from '../client';
import type { Command, CommandMap, CommandOutcome, CommandType, ErrorCode, Operation, OperationProgress, StateSnapshot } from '../protocol/v1';

export type FailureCode = ErrorCode | 'OFFLINE' | 'CANCELLED';
export class CommandFailure extends Error {
  constructor(readonly code: FailureCode, readonly detail?: string, readonly retryAfterMs?: number) { super(detail || code); }
}
export function asFailure(error: unknown): CommandFailure {
  return error instanceof CommandFailure ? error : new CommandFailure('INTERNAL');
}

/** The part of RemoteClient the screens use. */
export interface Transport {
  state: { snapshot?: StateSnapshot };
  command<K extends CommandType>(type: K, args: CommandMap[K]['args'], extra?: Pick<Command, 'confirmed' | 'expectedProfileRevision'>): Promise<CommandOutcome<K>>;
  operation(id: string, budgetMs?: number): Promise<Operation>;
  refresh(): Promise<void>;
}

/** Changes with the TV process, the active profile and its revision; empty without a session. */
export const sessionKey = (snapshot?: StateSnapshot) => snapshot ? `${snapshot.epoch}|${snapshot.profile.activeId}|${snapshot.profile.revision}` : '';

export type Sent<K extends CommandType> = { result: CommandMap[K]['result']; operationId?: never } | { operationId: string; result?: never };
export interface SendOptions {
  /** The person confirmed a dangerous action (stop, history removal, clearing a secret). */
  confirmed?: boolean;
}
export interface RunOptions extends SendOptions {
  onProgress?: (progress: OperationProgress | null) => void;
  /** Stops polling once nobody owns the result any more; the TV operation itself goes on. */
  alive?: () => boolean;
}
export interface Api {
  /** One command; an asynchronous one resolves as soon as the TV accepts it. */
  send<K extends CommandType>(type: K, args: CommandMap[K]['args'], options?: SendOptions): Promise<Sent<K>>;
  /** One command awaited to its final result, polling the operation if there is one. */
  run<K extends CommandType>(type: K, args: CommandMap[K]['args'], options?: RunOptions): Promise<CommandMap[K]['result']>;
  /** For a chain of commands: all of them belong to the session and profile that are current now. */
  pin(): Api;
}

export const POLL_MS = 1_000;
/** The TV gives an operation 120 s; allow for the network on top. */
export const OPERATION_LIMIT_MS = 150_000;
const POLL_FAILURES = 5;

interface Owner { key: string; revision: number }

/** Every command belongs to the session and profile it was started in. Once those move on,
 * nothing more is sent, polled or returned: the caller gets `CANCELLED`.
 */
export function createApi(transport: Transport, pause = (ms: number) => new Promise<void>(done => setTimeout(done, ms)), now = () => performance.now(),
  /** Hears about every operation the TV accepted, so that its progress can be shown elsewhere. */
  accepted?: (type: CommandType, operationId: string) => void): Api {
  const current = (): Owner | undefined => {
    const snapshot = transport.state.snapshot;
    return snapshot && { key: sessionKey(snapshot), revision: snapshot.profile.revision };
  };
  // Profile commands move the session on themselves.
  const moved = (type: CommandType, owner: Owner) => !type.startsWith('profiles.') && sessionKey(transport.state.snapshot) !== owner.key;
  const fail = (code: FailureCode, detail?: string, retryAfterMs?: number): never => {
    // A stale revision means the profile moved on: reload the snapshot so screens re-read their data.
    if (code === 'PROFILE_CHANGED' || code === 'NO_ACTIVE_PROFILE') void transport.refresh();
    // Messages that repeat the code, or the client's "HTTP_503" for a bare status, tell a person nothing.
    throw new CommandFailure(code, detail && detail !== code && !/^HTTP_\d+$/.test(detail) ? detail : undefined, retryAfterMs);
  };
  async function send<K extends CommandType>(type: K, args: CommandMap[K]['args'], owner: Owner | undefined, options?: SendOptions): Promise<Sent<K>> {
    if (!owner) return fail('OFFLINE');
    if (moved(type, owner)) return fail('CANCELLED');
    let outcome: CommandOutcome<K>;
    try { outcome = await transport.command(type, args, { expectedProfileRevision: owner.revision, ...(options?.confirmed ? { confirmed: true } : {}) }); }
    catch (error) {
      // Anything else is the client being disposed (session revoked): nobody waits for the answer.
      return fail(error instanceof RequestTimeout ? 'TIMEOUT' : error instanceof TypeError ? 'OFFLINE' : 'CANCELLED');
    }
    if (moved(type, owner)) return fail('CANCELLED');
    if (outcome.error) return fail(outcome.error.code, outcome.error.message, outcome.error.retryAfterMs ?? undefined);
    if (outcome.operationId === undefined) return { result: outcome.result as CommandMap[K]['result'] };
    accepted?.(type, outcome.operationId);
    return { operationId: outcome.operationId };
  }
  async function wait<K extends CommandType>(type: K, operationId: string, owner: Owner, options: RunOptions): Promise<CommandMap[K]['result']> {
    // Wall time, slow status requests included.
    const deadline = now() + OPERATION_LIMIT_MS;
    let failures = 0;
    for (;;) {
      if (moved(type, owner) || (options.alive && !options.alive())) return fail('CANCELLED');
      const left = deadline - now();
      if (left <= 0) return fail('TIMEOUT');
      let operation: Operation | undefined;
      try { operation = await transport.operation(operationId, left); failures = 0; }
      catch (error) {
        if (error instanceof RemoteRequestError) return fail(error.error.code, error.error.message);
        if (now() >= deadline) return fail('TIMEOUT');
        if (++failures >= POLL_FAILURES) return fail('OFFLINE');
      }
      if (moved(type, owner)) return fail('CANCELLED');
      if (operation?.state === 'running') options.onProgress?.(operation.progress ?? null);
      else if (operation?.state === 'succeeded') {
        if (operation.result?.commandType !== type) return fail('INTERNAL');
        return operation.result.result as CommandMap[K]['result'];
      } else if (operation?.state === 'failed') return fail(operation.error?.code ?? 'INTERNAL', operation.error?.message);
      else if (operation?.state === 'cancelled') return fail('CANCELLED');
      await pause(Math.max(0, Math.min(POLL_MS, deadline - now())));
    }
  }
  const view = (owner: () => Owner | undefined): Api => ({
    send: (type, args, options) => send(type, args, owner(), options),
    async run(type, args, options = {}) {
      const mine = owner();
      const sent = await send(type, args, mine, options);
      return sent.operationId !== undefined ? wait(type, sent.operationId, mine!, options) : sent.result!;
    },
    pin() { const mine = owner(); return view(() => mine); },
  });
  return view(current);
}
