import type { JSX } from '@solidjs/web';
import { go } from './navigate';

/** A real link (long press, accessibility) that navigates inside the app. */
export default function Link(props: { href: string; class?: string; label?: string; current?: boolean; children: JSX.Element }) {
  return <a href={props.href} class={props.class} aria-label={props.label} aria-current={props.current ? 'page' : undefined} onClick={event => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey) return;
    event.preventDefault(); go(props.href);
  }}>{props.children}</a>;
}
