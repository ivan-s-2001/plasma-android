import type { Command, CommandMap, CommandOutcome, CommandType, DomainRemoteEvent, Operation, RemoteError, RemoteEvent, StateSnapshot } from './protocol/v1';

export class RemoteRequestError extends Error {
  constructor(readonly status: number, readonly id: string | null, readonly error: RemoteError) { super(error.message); }
}
export class RequestTimeout extends Error { constructor() { super('Request timed out'); } }

export type LinkStatus = 'connecting' | 'connected' | 'offline' | 'pairing';
export interface ClientState { snapshot?: StateSnapshot; status: LinkStatus }
/** randomUUID requires HTTPS in mobile browsers; getRandomValues also works on LAN HTTP. */
export function commandId(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = [...bytes].map(b => b.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
export interface Socket {
  onopen: (() => void) | null;
  onclose: (() => void) | null;
  onmessage: ((event: { data: string }) => void) | null;
  onerror: (() => void) | null;
  close(): void;
}
export interface ClientOptions {
  fetch?: typeof fetch;
  socket?: (url: string, protocols: string[]) => Socket;
  baseUrl?: string;
  requestTimeoutMs?: number;
  /** Slow synchronous backend calls have their own budgets; overrides are per command. */
  commandTimeoutMs?: Partial<Record<CommandType, number>>;
  socketTimeoutMs?: number;
  /** A51 transport supplies its negotiated CSRF subprotocol encoding. */
  protocols?: (csrf: string) => string[];
  onState?: (state: ClientState) => void;
  onEvent?: (event: RemoteEvent) => void;
  onInvalidate?: (domains: string[]) => void;
}

/** Owns polling, socket and retries. dispose aborts all owned requests and timers.
 * Tokens stay in memory; pairing code calls setCsrf and start after success.
 */
export class RemoteClient {
  state: ClientState = { status: 'connecting' };
  private csrf = '';
  private fetcher: typeof fetch;
  private controller = new AbortController();
  private ws?: Socket;
  private timer?: ReturnType<typeof setTimeout>;
  private socketTimer?: ReturnType<typeof setTimeout>;
  private resume = () => {
    if (this.stopped || (typeof document !== 'undefined' && document.visibilityState !== 'visible')) return;
    const owner = this.controller, socket = this.ws;
    // Commands belong to the client lifetime, not the current browser visibility/socket.
    void this.refresh().then(() => {
      if (!this.stopped && owner === this.controller && socket === this.ws && this.state.status === 'connected') this.connect();
    });
  };
  private attempt = 0;
  private stopped = true;
  private syncing?: Promise<void>;
  private resyncRequested = false;
  private queue: DomainRemoteEvent[] = [];
  /** Profile-owned view data; cleared synchronously before observers see a switch. */
  readonly cache = new Map<string, unknown>();
  constructor(private options: ClientOptions = {}) { this.fetcher = options.fetch ?? globalThis.fetch.bind(globalThis); }
  setCsrf(token: string) { this.csrf = token; }
  private publish(status = this.state.status) { this.state = { ...this.state, status }; this.options.onState?.(this.state); }
  private url(path: string) { return new URL(path, this.options.baseUrl ?? location.origin).href; }
  async start() {
    this.dispose();
    this.stopped = false;
    this.controller = new AbortController();
    const owner = this.controller;
    if (typeof window !== 'undefined') window.addEventListener('online', this.resume);
    if (typeof document !== 'undefined') document.addEventListener('visibilitychange', this.resume);
    this.publish('connecting');
    await this.refresh();
    if (!this.stopped && owner === this.controller && this.state.status === 'connected') this.connect();
  }
  dispose() {
    this.stopped = true;
    this.controller.abort();
    clearTimeout(this.timer);
    this.closeSocket();
    if (typeof window !== 'undefined') window.removeEventListener('online', this.resume);
    if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', this.resume);
    this.queue = [];
    this.syncing = undefined;
    this.resyncRequested = false;
  }
  private unauthorized() {
    this.dispose(); this.csrf = ''; this.cache.clear();
    this.state = { status: 'pairing' }; this.publish();
  }
  private async request(path: string, init: RequestInit = {}, timeoutMs = this.options.requestTimeoutMs ?? 10_000) {
    const owner = this.controller.signal;
    owner.throwIfAborted();
    const request = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    let cancel: () => void = () => {};
    const interrupted = new Promise<never>((_, reject) => {
      cancel = () => { request.abort(); reject(owner.reason); };
      owner.addEventListener('abort', cancel, { once: true });
      timer = setTimeout(() => { request.abort(); reject(new RequestTimeout()); }, timeoutMs);
    });
    try {
      const { response, body } = await Promise.race([interrupted, (async () => {
        const response = await this.fetcher(this.url(path), { ...init, credentials: 'same-origin', signal: request.signal });
        const body: unknown = await response.json().catch(error => {
          if (!response.ok) return null;
          // A truncated JSON document can surface as SyntaxError instead of TypeError.
          throw error instanceof SyntaxError ? new TypeError('Incomplete JSON response', { cause: error }) : error;
        });
        if (response.ok && (body === null || typeof body !== 'object' || Array.isArray(body))) throw new TypeError('Invalid JSON response');
        return { response, body };
      })()]);
      owner.throwIfAborted();
      if (!response.ok) {
        const envelope = body as { id?: string | null; error?: RemoteError } | null;
        const error = envelope?.error ?? { code: response.status === 401 ? 'UNAUTHORIZED' : 'INTERNAL', message: `HTTP_${response.status}` } as RemoteError;
        if (response.status === 401) this.unauthorized();
        throw new RemoteRequestError(response.status, envelope?.id ?? null, error);
      }
      const token = response.headers.get('X-CSRF-Token');
      if (token) this.csrf = token;
      return body;
    } finally { clearTimeout(timer!); owner.removeEventListener('abort', cancel); }
  }
  refresh(): Promise<void> {
    if (this.syncing) return this.syncing;
    const job = this.loadSnapshot().finally(() => {
      if (this.syncing !== job) return;
      this.syncing = undefined;
      if (this.resyncRequested && !this.stopped) { this.resyncRequested = false; void this.refresh(); }
    });
    this.syncing = job;
    return job;
  }
  private async loadSnapshot() {
    const owner = this.controller;
    try {
      const next = await this.request('/api/state') as StateSnapshot;
      if (this.stopped || owner !== this.controller) return;
      const old = this.state.snapshot;
      if (old?.epoch === next.epoch && next.sequence < old.sequence) {
        this.scheduleRefresh(); return;
      }
      const profileChanged = !!old && (old.profile.activeId !== next.profile.activeId || old.profile.revision !== next.profile.revision);
      const changed = !old || profileChanged || old.epoch !== next.epoch ? ['catalog', 'library', 'settings'] :
        (Object.keys(next.revisions) as (keyof typeof next.revisions)[]).filter(k => next.revisions[k] !== old.revisions[k]);
      if (profileChanged || old?.epoch !== next.epoch) this.cache.clear();
      this.state = { snapshot: next, status: 'connected' };
      if (changed.length) this.options.onInvalidate?.(changed);
      this.publish();
      const queued = this.queue.splice(0);
      for (const event of queued) this.applyEvent(event);
    } catch {
      if (!this.stopped && owner === this.controller) { this.closeSocket(); this.publish('offline'); this.scheduleRefresh(); }
    }
  }
  private scheduleRefresh() {
    this.scheduleReconnect();
  }
  private delay() { return Math.min(30_000, 500 * 2 ** Math.min(this.attempt++, 6)); }
  private connect() {
    if (this.stopped) return;
    this.closeSocket();
    if (!this.csrf) { this.publish('offline'); this.scheduleReconnect(); return; }
    const url = this.url('/api/events').replace(/^http/, 'ws');
    const socket: Socket = (this.options.socket ?? ((u, p) => new WebSocket(u, p) as unknown as Socket))(url, this.options.protocols?.(this.csrf) ?? [`csrf.${this.csrf}`]);
    this.ws = socket;
    const idleProbe = () => {
      clearTimeout(this.socketTimer);
      this.socketTimer = setTimeout(async () => {
        const before = this.state.snapshot, messages = messageCount;
        await this.refresh();
        if (this.stopped || this.ws !== socket) return;
        const after = this.state.snapshot;
        if (messages === messageCount && before && after && (before.epoch !== after.epoch || before.sequence < after.sequence)) {
          this.connect(); // State advanced without WS events; replace only the subscription.
        } else idleProbe();
      }, 30_000);
    };
    let messageCount = 0;
    this.socketTimer = setTimeout(() => { this.closeSocket(); this.publish('offline'); this.scheduleReconnect(); }, this.options.socketTimeoutMs ?? 10_000);
    socket.onopen = () => { this.attempt = 0; idleProbe(); void this.refresh(); };
    socket.onmessage = e => {
      messageCount++; idleProbe();
      try { this.receive(JSON.parse(e.data) as RemoteEvent); }
      catch { void this.refresh(); }
    };
    socket.onerror = () => socket.close();
    socket.onclose = () => { if (!this.stopped) { this.closeSocket(); this.publish('offline'); this.scheduleReconnect(); } };
  }
  private closeSocket() {
    clearTimeout(this.socketTimer);
    if (this.ws) { const socket = this.ws; this.ws = undefined; socket.onopen = socket.onclose = socket.onmessage = socket.onerror = null; socket.close(); }
  }
  private scheduleReconnect() {
    clearTimeout(this.timer);
    const owner = this.controller;
    this.timer = setTimeout(async () => {
      await this.refresh();
      if (!this.stopped && owner === this.controller && this.state.status === 'connected') this.connect();
    }, this.delay());
  }
  receive(event: RemoteEvent) {
    if (this.stopped) return;
    if (event.type === 'session.revoked') { this.unauthorized(); return; }
    if (this.syncing) { if (this.queue.length < 256) this.queue.push(event); else { this.queue = []; this.ws?.close(); } return; }
    this.applyEvent(event);
  }
  private applyEvent(event: DomainRemoteEvent) {
    const snapshot = this.state.snapshot;
    if (!snapshot || event.epoch !== snapshot.epoch || event.sequence > snapshot.sequence + 1) { this.resync(); return; }
    if (event.sequence <= snapshot.sequence) return;
    const next = { ...snapshot, sequence: event.sequence };
    let invalidated: string[] = [];
    switch (event.type) {
      case 'playback.state': next.playback = event.data.playback; break;
      case 'playback.position': if (next.playback?.sessionId === event.data.sessionId) next.playback = { ...next.playback, ...event.data }; break;
      case 'profile.changed':
        this.cache.clear(); next.profile = event.data.profile; next.playback = null;
        invalidated = ['catalog', 'library', 'settings']; break;
      case 'library.changed': case 'settings.changed': {
        const key = event.type === 'library.changed' ? 'library' : 'settings';
        if (next.revisions[key] !== event.data.revision) {
          next.revisions = { ...next.revisions, [key]: event.data.revision }; invalidated = [key];
        }
        break;
      }
      case 'operation.progress': case 'operation.done': break;
      default: this.resync(); return;
    }
    this.state = { ...this.state, snapshot: next }; this.publish(); this.options.onEvent?.(event);
    if (invalidated.length) this.options.onInvalidate?.(invalidated);
  }
  private resync() { if (this.syncing) this.resyncRequested = true; else void this.refresh(); }
  async command<K extends CommandType>(type: K, args: CommandMap[K]['args'], extra: Pick<Command, 'confirmed' | 'expectedProfileRevision'> = {}): Promise<CommandOutcome<K>> {
    const command = { id: commandId(), type, args, ...extra };
    // Serialize once: retries preserve the id AND original profile revision/arguments.
    const body = JSON.stringify(command);
    // TorrentSelection waits up to 60 s for metadata; probes/OAuth startup also use network I/O.
    // Catalogue commands wait for TMDB on the TV, whose network timeout is 60 s.
    const budget = type === 'settings.test' ? 100_000 : type.startsWith('catalog.') || type === 'releases.files' || type === 'sync.connect' ? 70_000 : this.options.requestTimeoutMs ?? 10_000;
    const timeoutMs = this.options.commandTimeoutMs?.[type] ?? budget;
    for (let attempt = 0; ; attempt++) {
      try {
        return await this.request('/api/commands', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': this.csrf }, body }, timeoutMs) as CommandOutcome<K>;
      } catch (error) {
        if (error instanceof RemoteRequestError) {
          if (error.error.code === 'CSRF' && attempt === 0 && !this.stopped) { await this.refresh(); continue; }
          if (error.error.code === 'CSRF') this.unauthorized();
          return { id: error.id, error: error.error };
        }
        if (this.stopped || !(error instanceof TypeError || error instanceof RequestTimeout) || attempt >= 1) throw error;
      }
    }
  }
  /** `budgetMs` caps the whole call, retry included: the request in flight is aborted when it runs out. */
  async operation(id: string, budgetMs = Infinity): Promise<Operation> {
    const deadline = performance.now() + budgetMs;
    for (let attempt = 0; ; attempt++) {
      const timeout = Math.max(0, Math.min(this.options.requestTimeoutMs ?? 10_000, deadline - performance.now()));
      try { return await this.request(`/api/operations/${encodeURIComponent(id)}`, {}, timeout) as Operation; }
      catch (error) { if (this.stopped || !(error instanceof TypeError || error instanceof RequestTimeout) || attempt >= 1 || performance.now() >= deadline) throw error; }
    }
  }
}
