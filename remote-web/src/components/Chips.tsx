import { For, Show } from 'solid-js';
import Icon, { type IconName } from './Icon';

export function Chip(props: { label: string; active?: boolean; pressed?: boolean; icon?: IconName; onClick?: () => void; menu?: boolean }) {
  return <button type="button" class={['chip', { active: props.active }]} aria-pressed={props.pressed ? (props.active ? 'true' : 'false') : undefined} aria-haspopup={props.menu ? 'dialog' : undefined} onClick={() => props.onClick?.()}>
    <Show when={props.icon}><Icon name={props.icon!} /></Show>{props.label}
  </button>;
}
/** One horizontally scrolling line of season chips. */
export function SeasonChips(props: { seasons: number[]; selected: number | null; label: (season: number) => string; onSelect: (season: number) => void }) {
  return <div class="chips">
    <For each={props.seasons}>{season => <Chip pressed label={props.label(season)} active={props.selected === season} onClick={() => props.onSelect(season)} />}</For>
  </div>;
}
