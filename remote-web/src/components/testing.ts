/** Test doubles shared by the screen logic tests. */
import type { Api } from './api';
import type { CommandType, Release } from '../protocol/v1';

export function deferred<T = unknown>() {
  let resolve!: (value: T) => void, reject!: (reason: unknown) => void;
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail; });
  return { promise, resolve, reject };
}
export interface Call { type: CommandType; args: any; answer: ReturnType<typeof deferred<any>>; confirmed?: boolean }
/** Every command waits until the test answers it, unless `reply` answers at once. */
export function fakeApi(reply?: (type: CommandType, args: any) => unknown) {
  const calls: Call[] = [];
  const request = (type: CommandType, args: any, options?: { confirmed?: boolean }) => {
    const answer = deferred<any>();
    calls.push({ type, args, answer, ...(options?.confirmed ? { confirmed: true } : {}) });
    const value = reply?.(type, args);
    if (value !== undefined) { if (value instanceof Error) answer.reject(value); else answer.resolve(value); }
    return answer.promise;
  };
  const api: Api = { run: request, send: request, pin: () => api } as unknown as Api;
  return { api, calls, types: () => calls.map(call => call.type) };
}
export const tick = async (times = 12) => { for (let i = 0; i < times; i++) await Promise.resolve(); };
export const release = (releaseId: string, extra: Partial<Release> = {}): Release => ({ releaseId, sourceId: 'source', title: releaseId, tags: [], ...extra });
export const summary = (id: number, type: 'movie' | 'tv' = 'movie') => ({ mediaKey: `tmdb:${type}:${id}`, type, title: `Title ${id}` });
