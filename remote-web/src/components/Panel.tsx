import { onSettled } from 'solid-js';
import type { JSX } from '@solidjs/web';

/** One panel may replace another before the old one is gone, so the page lock is counted. */
let locks = 0;
const lock = (step: 1 | -1) => document.body.classList.toggle('sheet-open', (locks += step) > 0);

/** A modal bottom sheet with free content. The owner keeps its history entry (`useSheet`). */
export default function Panel(props: { title: string; class?: string; onClose: () => void; children: JSX.Element }) {
  let panel: HTMLDivElement | undefined;
  onSettled(() => {
    const previous = document.activeElement as HTMLElement | null;
    lock(1);
    panel?.focus({ preventScroll: true });
    const keys = (event: KeyboardEvent) => {
      if (event.key === 'Escape') { props.onClose(); return; }
      if (event.key !== 'Tab' || !panel) return;
      const stops = [...panel.querySelectorAll<HTMLElement>('button:not(:disabled), input:not(:disabled)')];
      const at = stops.indexOf(document.activeElement as HTMLElement);
      event.preventDefault();
      stops[event.shiftKey ? (at <= 0 ? stops.length : at) - 1 : (at + 1) % stops.length]?.focus();
    };
    window.addEventListener('keydown', keys);
    return () => {
      lock(-1);
      window.removeEventListener('keydown', keys);
      if (previous?.isConnected) previous.focus({ preventScroll: true });
    };
  });
  return <div class="sheet-layer">
    <button type="button" class="sheet-dim" tabindex="-1" aria-hidden="true" onClick={() => props.onClose()} />
    <div class={['sheet', 'panel', props.class]} role="dialog" tabindex="-1" aria-modal="true" aria-label={props.title} ref={element => { panel = element; }}>
      <span class="sheet-handle" aria-hidden="true" />
      <h2>{props.title}</h2>
      {props.children}
    </div>
  </div>;
}
