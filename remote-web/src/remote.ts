import { createSignal } from 'solid-js';
import { RemoteClient, type ClientState } from './client';
import type { RemoteEvent } from './protocol/v1';
export const [remoteState, setRemoteState] = createSignal<ClientState>({ status: 'connecting' });
const events = new Set<(event: RemoteEvent) => void>();
const invalidations = new Set<(domains: string[]) => void>();
export const remote = new RemoteClient({
  onState: setRemoteState,
  onEvent: event => events.forEach(listener => listener(event)),
  onInvalidate: domains => invalidations.forEach(listener => listener(domains)),
});
export function onRemoteEvent(listener: (event: RemoteEvent) => void) { events.add(listener); return () => events.delete(listener); }
export function onRemoteInvalidate(listener: (domains: string[]) => void) { invalidations.add(listener); return () => invalidations.delete(listener); }
