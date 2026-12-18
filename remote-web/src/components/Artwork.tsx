import { createSignal, Show } from 'solid-js';
import Icon from './Icon';

/** TMDB image over a placeholder: no URL or no internet never shows a broken picture. */
export default function Artwork(props: { url?: string | null; class?: string; eager?: boolean }) {
  const [failed, setFailed] = createSignal<string | null>(null);
  return <span class={['art', props.class]} aria-hidden="true">
    <Icon name="film" class="art-empty" />
    <Show when={props.url && props.url !== failed()}>
      <img src={props.url!} alt="" loading={props.eager ? 'eager' : 'lazy'} decoding="async" referrerpolicy="no-referrer" onError={() => setFailed(props.url!)} />
    </Show>
  </span>;
}
