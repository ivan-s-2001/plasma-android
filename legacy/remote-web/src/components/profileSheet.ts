/** Any screen can ask for the "TV profile" sheet; the shell owns the one instance. */
let open: (() => void) | undefined;
export function openProfile() { open?.(); }
export function hostProfile(show: () => void) {
  open = show;
  return () => { if (open === show) open = undefined; };
}
