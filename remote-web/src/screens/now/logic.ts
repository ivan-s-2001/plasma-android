import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { PlaybackAction, PlaybackCommandArgs, Track } from '../../protocol/v1';

export const SEEK_STEP_MS = 10_000;
/** How long the thumb stays where it was released while the TV has not caught up. */
export const SEEK_HOLD_MS = 4_000;
const BEHIND_MS = 3_000;
const AHEAD_MS = 6_000;
const FAILURE_SHOWN_MS = 6_000;

export interface ScrubState {
  /** Where the finger holds the thumb. */
  drag: number | null;
  /** A sent seek the TV has not reported back yet. */
  target: number | null;
}
/** What the thumb shows. The 1 Hz positions of the TV never move a held thumb, and a released one
 * only once the TV reports a position close to where it was sent.
 */
export function thumbPosition({ drag, target }: ScrubState, liveMs: number): number {
  if (drag !== null) return drag;
  return target === null || liveMs >= target - BEHIND_MS && liveMs <= target + AHEAD_MS ? liveMs : target;
}
export class Scrubber extends Controller<ScrubState> {
  private holding?: ReturnType<typeof setTimeout>;
  constructor() { super({ drag: null, target: null }); }
  move(positionMs: number) { this.set({ drag: positionMs }); }
  /** The position to seek to, or `null` when nothing was dragged. */
  release(): number | null {
    const target = this.state.drag;
    if (target === null) return null;
    clearTimeout(this.holding);
    this.holding = setTimeout(() => this.settle(), SEEK_HOLD_MS);
    this.set({ drag: null, target });
    return target;
  }
  /** The finger left without a new value. */
  cancel() { if (this.state.drag !== null) this.set({ drag: null }); }
  /** Stop holding the target: it was refused or has been held long enough. */
  settle() { clearTimeout(this.holding); if (this.state.target !== null) this.set({ target: null }); }
}

export type PlayerNotice = 'notReady' | 'noNext';
export interface PlayerState {
  /** The command waiting for the TV; seeking never waits for the previous seek. */
  busy: PlaybackAction | null;
  failure: CommandFailure | null;
  notice: PlayerNotice | null;
}
type Operand = Pick<PlaybackCommandArgs, 'positionMs' | 'offsetMs' | 'trackId'>;
const seeking = (action: PlaybackAction) => action === 'seek' || action === 'seekBy';

export class PlayerController extends Controller<PlayerState> {
  private fading?: ReturnType<typeof setTimeout>;
  constructor(private api: Api, private refresh: () => unknown) { super({ busy: null, failure: null, notice: null }); }
  /** Sends one command for the session the person was looking at; true when the TV applied it. */
  async send(sessionId: string, action: PlaybackAction, operand: Operand = {}): Promise<boolean> {
    if (!seeking(action)) {
      if (this.state.busy) return false;
      this.set({ busy: action });
    }
    this.clear();
    try {
      // "Stop" reaches this method only from the confirmation sheet.
      const { applied } = await this.api.run('playback.command', { sessionId, action, ...operand }, action === 'stop' ? { confirmed: true } : undefined);
      if (!applied) this.show({ notice: 'notReady' });
      return applied;
    } catch (error) {
      const failure = asFailure(error);
      // The TV plays something else now: take its state instead of telling about the old one.
      if (failure.code === 'STALE_PLAYBACK_SESSION') void this.refresh();
      else if (action === 'next' && failure.code === 'NOT_FOUND') this.show({ notice: 'noNext' });
      else if (failure.code !== 'CANCELLED') this.show({ failure });
      return false;
    } finally { if (!seeking(action)) this.set({ busy: null }); }
  }
  private clear() { clearTimeout(this.fading); if (this.state.failure || this.state.notice) this.set({ failure: null, notice: null }); }
  private show(patch: Partial<PlayerState>) {
    this.set(patch);
    clearTimeout(this.fading);
    this.fading = setTimeout(() => this.clear(), FAILURE_SHOWN_MS);
  }
}

export const selectedTrack = (tracks: Track[]) => tracks.find(track => track.selected);
/** Fraction of the bar, safe for an unknown duration. */
export const fraction = (positionMs: number, durationMs: number) => durationMs > 0 ? Math.min(1, Math.max(0, positionMs / durationMs)) : 0;
