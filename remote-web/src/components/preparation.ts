/** What the TV is doing between "Watch on TV" and the picture: the play operation of this phone. */
import type { ErrorCode, Operation, RemoteError } from '../protocol/v1';
import { Controller } from './store';

export const PREPARATION_POLL_MS = 1_000;
/** Stages of a play operation in the order the TV reports them; "queued" and "picking" look the same to a person. */
export const STAGES = ['picking', 'metadata', 'buffering', 'player'] as const;
export type Stage = typeof STAGES[number];

export interface PreparationState {
  operationId: string | null;
  /** `manual` and `external`: the TV took over and no playback will report to the phone. */
  phase: 'idle' | 'running' | 'failed' | 'manual' | 'external';
  stage: Stage;
  error: RemoteError | null;
}
const idle: PreparationState = { operationId: null, phase: 'idle', stage: 'picking', error: null };

/** The step of the list a reported stage belongs to; an unknown stage keeps the current step. */
export function stageOf(reported: string | undefined, current: Stage): Stage {
  if (reported === 'queued') return 'picking';
  return STAGES.find(stage => stage === reported) ?? current;
}

export interface OperationSource {
  operation(id: string): Promise<Operation>;
  /** True for an answer that means "no such operation", not a lost connection. */
  gone(error: unknown): boolean;
}

export class PreparationController extends Controller<PreparationState> {
  /** Operations that already ended; a stale snapshot must not bring one back. */
  private ended = new Set<string>();
  /** Whether this page saw the operation run: only then is its failure worth a message. */
  private witnessed = false;
  private polling?: string;
  private reported?: string;
  constructor(private source: OperationSource, private pause = (ms: number) => new Promise<void>(done => setTimeout(done, ms))) {
    super({ ...idle });
  }
  /** The TV accepted a play command of this phone. */
  accept(operationId: string) { this.follow(operationId, true); }
  /** The snapshot names a running preparation, for instance after a page reload. */
  adopt(operation: Operation | null | undefined) {
    if (!operation || this.state.phase === 'running' || this.ended.has(operation.operationId)) return;
    this.follow(operation.operationId, false);
    this.apply(operation);
  }
  private follow(operationId: string, witnessed: boolean) {
    if (this.state.operationId === operationId) return;
    this.witnessed = witnessed;
    this.reported = undefined;
    this.set({ ...idle, operationId, phase: 'running' });
    if (this.watched) void this.poll();
  }
  /** News about an operation, from the event stream or a status request. */
  apply(operation: Operation) {
    if (operation.operationId !== this.state.operationId || this.state.phase !== 'running') return;
    this.reported = operation.progress?.stage ?? this.reported;
    if (operation.state === 'running') {
      this.witnessed = true;
      this.set({ stage: stageOf(this.reported, this.state.stage) });
      return;
    }
    this.ended.add(operation.operationId);
    if (operation.state === 'failed' && this.witnessed) { this.set({ phase: 'failed', error: operation.error ?? { code: 'INTERNAL' as ErrorCode, message: '' } }); return; }
    const session = (operation.result?.result as { sessionId?: string } | null | undefined)?.sessionId;
    if (operation.state === 'succeeded' && !session && this.witnessed && (this.reported === 'manual' || this.reported === 'external')) {
      this.set({ phase: this.reported });
      return;
    }
    this.set({ ...idle });
  }
  /** A picture is on the TV: a message about the TV taking over is out of date. */
  playing() { if (this.state.phase !== 'running' && this.state.phase !== 'idle') this.set({ ...idle }); }
  dismiss() { if (this.state.phase !== 'running') this.set({ ...idle }); }
  protected attached() { if (this.state.phase === 'running') void this.poll(); }
  /** Events can be lost or arrive before the command answer; the status request cannot. */
  private async poll() {
    const operationId = this.state.operationId;
    if (!operationId || this.polling === operationId) return;
    this.polling = operationId;
    try {
      // Nobody reads the result while no screen shows it; attaching starts the loop again.
      while (this.watched && this.state.operationId === operationId && this.state.phase === 'running') {
        try { this.apply(await this.source.operation(operationId)); }
        catch (error) {
          if (this.source.gone(error) && this.state.operationId === operationId) { this.ended.add(operationId); this.set({ ...idle }); }
        }
        if (this.state.operationId === operationId && this.state.phase === 'running') await this.pause(PREPARATION_POLL_MS);
      }
    } finally { if (this.polling === operationId) this.polling = undefined; }
  }
}
