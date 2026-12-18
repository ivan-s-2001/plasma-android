import { asFailure, type Api, type CommandFailure } from '../../components/api';
import { Controller } from '../../components/store';
import type { Profile, ProfileSnapshot } from '../../protocol/v1';

export const PIN_LENGTH = 4;
/** Shown when the TV locks the PIN without saying for how long. */
const DEFAULT_LOCK_MS = 30_000;

export interface ProfileState {
  selected: string | null;
  /** Lives only here and in the input; emptied after every answer and when the sheet goes. */
  pin: string;
  busy: boolean;
  failure: CommandFailure | null;
  /** Time left before the TV accepts another PIN for the selected profile. */
  lockedMs: number;
}

export interface ProfileSource {
  snapshot(): ProfileSnapshot | undefined;
  /** Reads the TV state again after a switch or an outdated attempt. */
  refresh(): unknown;
}

/** The "TV profile" sheet: one per opening. */
export class ProfileController extends Controller<ProfileState> {
  private locks = new Map<string, number>();
  private ticking?: ReturnType<typeof setInterval>;
  private disposed = false;
  constructor(private api: Api, private source: ProfileSource, private now = Date.now) {
    super({ selected: null, pin: '', busy: false, failure: null, lockedMs: 0 });
  }
  private profile(id: string | null): Profile | undefined { return this.source.snapshot()?.profiles.find(item => item.id === id); }
  /** The selected profile when switching to it is possible at all. */
  get target(): Profile | undefined {
    const profile = this.profile(this.state.selected);
    return profile && profile.id !== this.source.snapshot()?.activeId ? profile : undefined;
  }
  select(id: string) {
    if (this.state.busy || id === this.state.selected) return;
    this.set({ selected: id, pin: '', failure: null });
    this.tick();
  }
  setPin(raw: string) {
    if (this.state.busy || this.state.lockedMs) return;
    const pin = raw.replace(/\D/g, '').slice(0, PIN_LENGTH);
    if (pin !== this.state.pin) this.set({ pin, ...(pin && this.state.failure?.code === 'PIN_INCORRECT' ? { failure: null } : {}) });
  }
  get ready() {
    const target = this.target;
    return !!target && !this.state.busy && !this.state.lockedMs && (!target.hasPin || this.state.pin.length === PIN_LENGTH);
  }
  /** True when the TV switched. */
  async submit(): Promise<boolean> {
    const target = this.target;
    if (!target || !this.ready) return false;
    const pin = this.state.pin;
    this.set({ busy: true, failure: null });
    try {
      await this.api.run('profiles.switch', { profileId: target.id, ...(target.hasPin ? { pin } : {}) });
      if (!this.disposed) this.set({ busy: false, pin: '' });
      void this.source.refresh();
      return true;
    } catch (error) {
      const failure = asFailure(error);
      if (this.disposed) return false;
      if (failure.code === 'PIN_LOCKED') this.locks.set(target.id, this.now() + (failure.retryAfterMs ?? DEFAULT_LOCK_MS));
      this.set({ busy: false, pin: '', failure: failure.code === 'CANCELLED' ? null : failure });
      this.tick();
      return false;
    }
  }
  /** Counts the lock of the selected profile down once a second. */
  private tick() {
    clearInterval(this.ticking);
    const update = () => {
      const left = Math.max(0, (this.locks.get(this.state.selected ?? '') ?? 0) - this.now());
      if (!left) clearInterval(this.ticking);
      if (left !== this.state.lockedMs) this.set({ lockedMs: left, ...(!left && this.state.failure?.code === 'PIN_LOCKED' ? { failure: null } : {}) });
    };
    this.ticking = setInterval(update, 1_000);
    update();
  }
  /** The sheet closed, by hand or because the profiles changed on the TV: digits and timers go with it. */
  dispose() {
    this.disposed = true;
    clearInterval(this.ticking);
    this.set({ pin: '', busy: false });
  }
}
