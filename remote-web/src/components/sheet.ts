import { createSignal, onSettled } from 'solid-js';

/** A bottom sheet owns one history entry, so the browser "Back" closes it and keeps the screen. */
export function useSheet<K extends string>() {
  const [open, setOpen] = createSignal<K | null>(null);
  let shown = false;
  const closed = () => { shown = false; setOpen(null); };
  onSettled(() => {
    window.addEventListener('popstate', closed);
    return () => {
      window.removeEventListener('popstate', closed);
      // The screen went away under an open sheet (the TV changed the profile): drop its history entry too.
      if (shown && history.state?.sheet) history.back();
    };
  });
  return {
    open,
    show(kind: K) {
      if (shown) return;
      shown = true;
      history.pushState({ plasmaRemote: true, sheet: true }, '', location.href);
      setOpen(() => kind);
    },
    close() { if (shown) history.back(); },
    /** Replaces the open sheet, for instance with a confirmation; "Back" still closes just once. */
    swap(kind: K) { if (shown) setOpen(() => kind); },
  };
}
