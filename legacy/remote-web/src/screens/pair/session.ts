import { remote } from '../../remote';
import { PairController, requestPair, takePairToken } from './logic';

export const pairing = new PairController({
  request: requestPair,
  checkSession: async () => {
    await remote.start();
    return remote.state.status === "connected" ? "valid" : remote.state.status === "pairing" ? "unauthorized" : "offline";
  },
  connect: async () => { await remote.start(); return remote.state.status === 'connected'; },
});

/** Starts the connection, entering by the QR token when the address carries one. */
export function boot() {
  const scanned = () => takePairToken(location, history);
  const token = scanned();
  if (token) void pairing.submitToken(token); else void remote.start();
  // A QR scanned while the page is already open only changes the fragment.
  const rescan = () => { const next = scanned(); if (next) void pairing.submitToken(next); };
  window.addEventListener('hashchange', rescan);
  return () => { window.removeEventListener('hashchange', rescan); remote.dispose(); };
}
