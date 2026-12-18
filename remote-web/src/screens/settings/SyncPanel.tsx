import { Show } from 'solid-js';
import { Spinner } from '../../components/Busy';
import { failureText, failureTitle } from '../../components/failure';
import Icon from '../../components/Icon';
import { useController } from '../../components/solid';
import { t } from '../../i18n';
import { remoteState } from '../../remote';
import { signInUrl } from './logic';
import { syncController } from './session';

/** `sync.connect` starts the TV's own sign-in; the phone opens the provider page and shows the code. */
export default function SyncPanel() {
  const controller = syncController();
  const state = useController(controller);
  const link = () => remoteState().snapshot?.connections.sync;
  const connect = () => {
    // Opened by the tap itself: a tab opened after the TV answers would be blocked.
    const tab = window.open('', '_blank');
    if (tab) tab.opener = null;
    void controller.connect(tab ? { go: url => tab.location.replace(url), close: () => tab.close() } : undefined);
  };
  const url = () => signInUrl(state().result?.authorizationUrl);
  const failure = () => {
    const current = state().failure;
    if (!current) return null;
    return current.code === 'NOT_CONFIGURED' ? { title: t('syncUnavailable'), text: undefined } : { title: failureTitle(current), text: failureText(current) };
  };
  return <section class="sync">
    <p class="sync-status">{t(link() === 'connected' ? 'syncConnected' : link() === 'unreachable' ? 'syncFailing' : link() === 'connecting' ? 'statusConnecting' : 'syncNotConnected')}</p>
    <p class="field-caption">{t('syncText')}</p>
    <Show when={state().result}>
      <Show when={url() || state().result?.userCode} fallback={<div class="result success" role="status"><Icon name="check" /><span>{t('syncAlready')}</span></div>}>
        <div class="sign-in" role="status">
          <Show when={state().result?.userCode}>{code => <><span class="field-label">{t('syncCode')}</span><strong class="sign-in-code">{code()}</strong></>}</Show>
          <p class="field-caption">{t('syncHint')}</p>
          <Show when={url()}>{href => <a class="btn secondary wide" href={href()} target="_blank" rel="noopener noreferrer"><Icon name="external" />{t('syncOpen')}</a>}</Show>
        </div>
      </Show>
    </Show>
    <Show when={failure()}>{current => <div class="result warning" role="alert"><Icon name="info" /><span>{current().title}<Show when={current().text}><small>{current().text}</small></Show></span></div>}</Show>
    <button type="button" class="btn primary wide" disabled={state().pending} aria-busy={state().pending ? 'true' : undefined} onClick={connect}>
      <Show when={state().pending} fallback={t('syncConnect')}><Spinner />{t('sending')}</Show>
    </button>
  </section>;
}
