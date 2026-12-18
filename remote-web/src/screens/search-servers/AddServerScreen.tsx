import { onCleanup, Show } from 'solid-js';
import Busy, { Spinner } from '../../components/Busy';
import { failureText, failureTitle } from '../../components/failure';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import { useController } from '../../components/solid';
import { goBack } from '../../router';
import { t } from '../../i18n';
import { REASONS } from '../settings/fields';
import type { ServerType } from './add';
import { addServerController } from './session';
import './search-servers.css';

/** Adding one own server (design system 8.16, mockup phone-search-add). The TV cannot probe
 * before saving, so «Проверить» saves first and turns the server off when it fails.
 */
export default function AddServerScreen() {
  const controller = addServerController();
  onCleanup(() => controller.reset());
  const state = useController(controller);
  const locked = () => !!state().saved || !!state().unknown;
  const busy = () => state().saving || state().checking;
  /** A rollback removed the stored key: the form asks for it again before any save or check. */
  const keyReentry = () => state().keyLost && state().serverType === 'JACKETT' && !state().key.trim();
  const problemText = () => state().problem === 'errRequired' ? t('errRequired') : state().problem === 'errRejected' ? t('errRejected') : null;
  const checkFailed = () => { const test = state().test; return !!test && test.status !== 'connected' && !state().testFailure && state().saved?.enabled === false; };
  const finish = () => goBack();
  return <>
    <Header back title={t('addServerTitle')} />
    <form class="settings-form add-server" onSubmit={event => { event.preventDefault(); if (!busy() && !locked() && !keyReentry()) void controller.save().then(saved => { if (saved) finish(); }); }}>
      <div class="setting">
        <span class="field-label" id="add-type">{t('typeLabel')}</span>
        <div class="segment" role="radiogroup" aria-labelledby="add-type">
          {(['JACRED', 'JACKETT'] as ServerType[]).map(type =>
            <button type="button" role="radio" aria-checked={state().serverType === type ? 'true' : 'false'} disabled={locked() || busy()}
              class={{ on: state().serverType === type }} onClick={() => controller.edit({ serverType: type })}>
              {type === 'JACRED' ? 'JacRed' : 'Jackett'}
            </button>)}
        </div>
      </div>
      <div class="setting">
        <label for="add-url">{t('addressLabel')}</label>
        <input id="add-url" class="input" type="url" inputmode="url" autocapitalize="off" autocomplete="off" spellcheck="false"
          placeholder={t('addressPlaceholder')} value={state().url} disabled={locked() || busy()} aria-invalid={state().problem ? 'true' : undefined}
          onInput={event => controller.edit({ url: event.currentTarget.value })} />
        <Show when={problemText()}><p class="inline-error" role="alert">{problemText()}</p></Show>
      </div>
      <Show when={state().serverType === 'JACKETT'}>
        <div class="setting">
          <label for="add-key">{t('apiKeyLabel')}</label>
          <input id="add-key" class="input" type="password" autocomplete="off" value={state().key} disabled={locked() || busy()}
            onInput={event => controller.edit({ key: event.currentTarget.value })} />
          <Show when={keyReentry()}><p class="inline-error" role="alert">{t('keyLostText')}</p></Show>
          <p class="field-caption">{t('apiKeyCaption')}</p>
        </div>
      </Show>
      <div class="setting">
        <label for="add-name">{t('nameLabel')}</label>
        <input id="add-name" class="input" type="text" value={state().name} disabled={locked() || busy()}
          placeholder={t('namePlaceholder')} onInput={event => controller.edit({ name: event.currentTarget.value })} />
      </div>
      <Show when={state().test}>{test => <div class={['result', test().status === 'connected' ? 'success' : 'warning']} role="status">
        <Icon name={test().status === 'connected' ? 'check' : 'info'} />
        <span>{t(REASONS[test().reason])}</span>
      </div>}</Show>
      <Show when={checkFailed()}><p class="field-caption" role="status">{t('savedDisabled')}</p></Show>
      <Show when={state().testFailure}>{failure => <div class="result warning" role="alert">
        <Icon name="info" /><span>{failureTitle(failure())}<Show when={failureText(failure())}><small>{failureText(failure())}</small></Show></span>
      </div>}</Show>
      <Show when={state().failure}>{failure => <div class="result warning" role="alert">
        <Icon name="info" /><span>{failureTitle(failure())}<Show when={failureText(failure())}><small>{failureText(failure())}</small></Show></span>
      </div>}</Show>
      <Show when={state().unknown}><div class="result warning" role="alert">
        <Icon name="info" /><span>{t('unknownRecordText')}</span>
      </div></Show>
      <div class="panel-actions form-actions">
        <Show when={state().unknown}><button type="button" class="btn secondary grow" disabled={state().resolving} aria-busy={state().resolving ? 'true' : undefined}
          onClick={() => void controller.resolveUnknown()}>
          <Show when={state().resolving} fallback={t('checkAndRemove')}><Spinner />{t('checkAndRemove')}</Show>
        </button></Show>
        <Show when={locked()} fallback={<>
          <button type="submit" class="btn primary grow" disabled={busy() || keyReentry()} aria-busy={state().saving ? 'true' : undefined}>
            <Show when={state().saving} fallback={t('save')}><Spinner />{t('saving')}</Show>
          </button>
          <button type="button" class="btn secondary grow" disabled={busy() || keyReentry()} aria-busy={state().checking ? 'true' : undefined}
            onClick={() => void controller.check()}>
            <Show when={state().checking} fallback={t('check')}><Spinner />{t('checking')}</Show>
          </button>
        </>}>
          <button type="button" class="btn primary grow" onClick={finish}>{t('done')}</button>
        </Show>
      </div>
    </form>
  </>;
}

