import { Show } from 'solid-js';
import Icon, { type IconName } from './Icon';

/** Empty and error states (design system 8.14). */
export default function StateBlock(props: { icon?: IconName; title: string; text?: string; action?: string; onAction?: () => void; error?: boolean }) {
  return <div class={['state', { error: props.error }]} role={props.error ? 'alert' : 'status'}>
    <span class="state-plate"><Icon name={props.icon ?? 'info'} /></span>
    <h2>{props.title}</h2>
    <Show when={props.text}><p>{props.text}</p></Show>
    <Show when={props.action}><button type="button" class="btn secondary" onClick={() => props.onAction?.()}>{props.action}</button></Show>
  </div>;
}
