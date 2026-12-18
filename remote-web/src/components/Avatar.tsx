import { Show } from 'solid-js';
import Icon from './Icon';
import './avatar.css';

/** Profile avatar (design system 8.20): the first letter of the name on the profile's colour. */
export default function Avatar(props: { name?: string; color?: string; size?: 'header' | 'row'; locked?: boolean }) {
  return <span class={['avatar', props.size === 'row' && 'avatar-row']} data-color={props.color} aria-hidden="true">
    {[...props.name ?? ''][0]?.toLocaleUpperCase() ?? 'P'}
    <Show when={props.locked}><span class="avatar-lock"><Icon name="lock" /></span></Show>
  </span>;
}
