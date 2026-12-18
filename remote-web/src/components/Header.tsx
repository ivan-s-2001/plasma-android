import { Show } from 'solid-js';
import { t } from '../i18n';
import { remoteState } from '../remote';
import { currentRoute, goBack } from '../router';
import Avatar from './Avatar';
import Icon from './Icon';
import { go } from './navigate';
import { parentPath, screenOf } from './paths';
import { openProfile } from './profileSheet';

/** A tab root shows the TV status and profile; a nested screen shows "Back". */
export default function Header(props: { title?: string; back?: boolean; overlay?: boolean }) {
  const online = () => remoteState().status === 'connected';
  const profile = () => remoteState().snapshot?.profile.profiles.find(item => item.id === remoteState().snapshot?.profile.activeId);
  // In-app history goes back; a screen opened by its address goes up one level.
  const back = () => history.state?.plasmaRemote ? goBack() : go(parentPath(screenOf(currentRoute())));
  return <>
    <header class={['top', { overlay: props.overlay }]}>
      <Show when={props.back}>
        <button type="button" class="back" aria-label={t('back')} onClick={back}><Icon name="chevron" /></button>
      </Show>
      <h1>{props.title}</h1>
      <Show when={!props.back}>
        <span class={['tv-status', { offline: !online() }]} role="status">
          <span class="dot" />{online() ? remoteState().snapshot?.tvName ?? t('tvDefault') : t('offline')}
        </span>
        <button type="button" class="profile" aria-label={`${t('profile')}: ${profile()?.name ?? ''}`} aria-haspopup="dialog" onClick={openProfile}>
          <Avatar name={profile()?.name} color={profile()?.color} />
        </button>
      </Show>
    </header>
    <Show when={props.back && remoteState().status === 'offline'}>
      <p class="offline-note" role="status">{t('offline')}</p>
    </Show>
  </>;
}
