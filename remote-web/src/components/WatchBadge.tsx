import { Match, Show, Switch } from 'solid-js';
import { t } from '../i18n';
import type { Watch } from './format';
import Icon from './Icon';

const RING = 2 * Math.PI * 9;
export function Ring(props: { fraction: number }) {
  return <svg class="ring" viewBox="0 0 24 24" aria-hidden="true">
    <circle class="ring-track" cx="12" cy="12" r="9" />
    <circle class="ring-done" cx="12" cy="12" r="9" stroke-dasharray={`${props.fraction * RING} ${RING}`} transform="rotate(-90 12 12)" />
  </svg>;
}
/** Status on artwork (design system 7.3a); nothing for unwatched items. Episode stills (8.16)
 * keep the corner for the check mark and show progress as the bar only.
 */
export default function WatchBadge(props: { watch: Watch; still?: boolean }) {
  const percent = () => props.watch.state === 'progress' ? Math.round(props.watch.fraction * 100) : 0;
  return <Switch>
    <Match when={props.watch.state === 'watched'}>
      <span class="badge" role="img" aria-label={t('watched')}><Icon name="check" class="badge-check" /></span>
    </Match>
    <Match when={props.watch.state === 'progress'}>
      <Show when={!props.still}><span class="badge" aria-hidden="true"><Ring fraction={percent() / 100} /></span></Show>
      <span class="progress" role="img" aria-label={`${t('watching')}, ${percent()}%`}><span style={{ width: `${percent()}%` }} /></span>
    </Match>
  </Switch>;
}
