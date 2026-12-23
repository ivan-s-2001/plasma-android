import { Controller } from '../../components/store';
import type { RemoteError } from '../../protocol/v1';
import type { PairRequest } from '../../protocol/v1';

export const CODE_LENGTH = 6;
/** The TV replaces the code after this many wrong attempts (15-phone-remote, "Защита"). */
export const CODE_ATTEMPTS = 8;
const TIMEOUT_MS = 10_000;

export type PairBody = PairRequest;
export type PairResult = 'ok' | 'invalid' | 'limited' | 'offline';

/** Digits of a typed or pasted value; a pasted sentence yields its six-digit group. */
export function extractCode(text: string): string {
  const group = text.match(/(?<!\d)\d{3}[\s-]?\d{3}(?!\d)/)?.[0];
  return (group ?? text).replace(/\D/g, '').slice(0, CODE_LENGTH);
}
/** `#pair=<token>` from the QR code. */
export function tokenFromHash(hash: string): string | null {
  const raw = /^#(?:.*&)?pair=([^&]+)/.exec(hash)?.[1];
  if (!raw) return null;
  try { return decodeURIComponent(raw); } catch { return null; }
}
/** Reads the token and removes it from the address bar and history before anything else happens. */
export function takePairToken(page: Pick<Location, 'hash' | 'pathname' | 'search'>, history: Pick<History, 'state' | 'replaceState'>): string | null {
  const token = tokenFromHash(page.hash);
  if (token !== null) history.replaceState(history.state, '', page.pathname + page.search);
  return token;
}

/** `POST /api/pair` is not a protocol command: no CSRF, success sets the session cookie, and the
 * CSRF token then arrives with `GET /api/state`. Codes and tokens are never stored or logged.
 */
export async function requestPair(body: PairBody, fetcher: typeof fetch = (input, init) => fetch(input, init), timeoutMs = TIMEOUT_MS): Promise<PairResult> {
  const abort = new AbortController();
  const timer = setTimeout(() => abort.abort(), timeoutMs);
  try {
    const response = await fetcher('/api/pair', { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), signal: abort.signal });
    if (response.ok) return 'ok';
    const failure = await response.json().then((value: { error?: RemoteError } | null) => value?.error, () => undefined);
    if (response.status === 429 || failure?.code === 'RATE_LIMITED') return 'limited';
    return response.status >= 400 && response.status < 500 ? 'invalid' : 'offline';
  } catch { return 'offline'; }
  finally { clearTimeout(timer); }
}

export type PairMessage = 'wrong' | 'rotated' | 'offline' | 'qr' | 'incomplete';
export interface PairState { code: string; pending: boolean; byQr: boolean; message: PairMessage | null }

export class PairController extends Controller<PairState> {
  private failures = 0;
  /** `connect` starts the client and tells whether the TV accepted the session. */
  constructor(private deps: { request: (body: PairBody) => Promise<PairResult>; connect: () => Promise<boolean>; checkSession: () => Promise<"valid" | "unauthorized" | "offline"> }) {
    super({ code: '', pending: false, byQr: false, message: null });
  }
  setCode(text: string) {
    if (this.state.pending) return;
    const code = extractCode(text);
    if (code !== this.state.code) this.set({ code, message: null });
  }
  async submit() {
    const { code, pending } = this.state;
    if (pending) return;
    if (code.length !== CODE_LENGTH) { this.set({ message: 'incomplete' }); return; }
    this.set({ pending: true, message: null });
    const result = await this.deps.request({ code });
    if (result === 'ok') {
      this.failures = 0;
      await this.deps.connect();
      this.set({ pending: false, code: '' });
    } else if (result === 'offline') this.set({ pending: false, message: 'offline' });
    else {
      const rotated = result === 'limited' || ++this.failures >= CODE_ATTEMPTS;
      if (rotated) this.failures = 0;
      this.set({ pending: false, code: '', message: rotated ? 'rotated' : 'wrong' });
    }
  }
  /** Entry from the QR code: no screen while it works; the session may also already be valid. */
  async submitToken(token: string) {
    if (this.state.pending) return;
    this.set({ pending: true, byQr: true, message: null });
    const session = await this.deps.checkSession();
    if (session !== "unauthorized") {
      this.set({ pending: false, byQr: false, message: session === "valid" ? null : "offline" });
      return;
    }
    const result = await this.deps.request({ token });
    // An earlier session may still be valid: then a stale token needs no explanation, now or later.
    const accepted = await this.deps.connect();
    this.set({ pending: false, byQr: false, message: accepted || result === 'ok' ? null : result === 'offline' ? 'offline' : 'qr' });
  }
}
