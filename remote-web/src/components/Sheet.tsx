import { For, onSettled, Show } from 'solid-js';
import Icon from './Icon';

export interface Option { id: string; label: string; caption?: string; disabled?: boolean }
export default function Sheet(props: { title: string; text?: string; options: Option[]; selected: string; onSelect: (id: string) => void; onClose: () => void }) {
  let panel: HTMLDivElement | undefined;
  onSettled(() => {
    const previous = document.activeElement as HTMLElement | null;
    document.body.classList.add('sheet-open');
    // Focus the dialog itself: no row looks pre-selected after a tap, keyboard users tab into the list.
    panel?.focus({ preventScroll: true });
    const keys = (event: KeyboardEvent) => {
      if (event.key === 'Escape') { props.onClose(); return; }
      if (event.key !== 'Tab' || !panel) return;
      // A modal sheet keeps the keyboard inside: Tab cycles through its rows.
      const rows = [...panel.querySelectorAll<HTMLElement>('button:not(:disabled)')], at = rows.indexOf(document.activeElement as HTMLElement);
      event.preventDefault();
      rows[event.shiftKey ? (at <= 0 ? rows.length : at) - 1 : (at + 1) % rows.length]?.focus();
    };
    window.addEventListener('keydown', keys);
    return () => {
      document.body.classList.remove('sheet-open');
      window.removeEventListener('keydown', keys);
      previous?.focus({ preventScroll: true });
    };
  });
  return <div class="sheet-layer">
    <button type="button" class="sheet-dim" tabindex="-1" aria-hidden="true" onClick={() => props.onClose()} />
    <div class="sheet" role="dialog" tabindex="-1" aria-modal="true" aria-label={props.title} ref={element => { panel = element; }}>
      <span class="sheet-handle" aria-hidden="true" />
      <h2>{props.title}</h2>
      <Show when={props.text}><p class="sheet-text">{props.text}</p></Show>
      <div class="sheet-list" role="radiogroup">
        <For each={props.options} keyed={option => option.id}>{option => <button type="button" class="sheet-row" role="radio" aria-checked={props.selected === option().id ? 'true' : 'false'} disabled={option().disabled} onClick={() => props.onSelect(option().id)}>
          <span>{option().label}<Show when={option().caption}><small>{option().caption}</small></Show></span><Show when={props.selected === option().id}><Icon name="check" /></Show>
        </button>}</For>
      </div>
    </div>
  </div>;
}
