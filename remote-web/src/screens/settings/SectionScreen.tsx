import { For, Match, onSettled, Show, Switch, untrack } from 'solid-js';
import Busy, { Spinner } from '../../components/Busy';
import ConfirmSheet from '../../components/ConfirmSheet';
import { failureText, failureTitle } from '../../components/failure';
import { fill } from '../../components/format';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { language, t } from '../../i18n';
import type { SettingField, SettingsTestResult, SettingsTestTarget } from '../../protocol/v1';
import FieldControl from './FieldControl';
import { controlOf, local, REASONS } from './fields';
import SecretField from './SecretField';
import { sectionForm, settingsController } from './session';
import SyncPanel from './SyncPanel';
import '../../components/panel.css';
import './settings.css';

/** Sections with a connection check of their own (`settings.test`). Fields never come from here. */
const CHECKS: Record<string, SettingsTestTarget> = { TORRSERVER: 'torrServer' };

function TestResult(props: { result: SettingsTestResult }) {
  const ok = () => props.result.reason === 'ok';
  const text = () => {
    const message = props.result.message ? local(props.result.message, language()) : t(REASONS[props.result.reason]);
    const details = ok() ? [props.result.version, props.result.latencyMs != null ? fill(t('latency'), { n: props.result.latencyMs }) : null] : [];
    return [message, ...details].filter(Boolean).join(' · ');
  };
  return <div class={['result', ok() ? 'success' : 'warning']} role="status"><Icon name={ok() ? 'check' : 'info'} /><span>{text()}</span></div>;
}

function Form(props: { sectionId: string }) {
  const sectionId = untrack(() => props.sectionId);
  const settings = settingsController();
  const form = sectionForm(sectionId);
  const state = useController(form);
  const loaded = useController(settings);
  const sheet = useSheet<'clear'>();
  let clearing: SettingField | undefined;
  const fields = () => { loaded(); return form.fields; };
  const dirty = () => { state(); loaded(); return form.dirty; };
  const stored = (key: string) => loaded().settings?.values[key];
  const draft = (field: SettingField) => { state(); loaded(); return form.value(field); };
  const target = CHECKS[sectionId];
  return <Show when={fields().length} fallback={<StateBlock icon="settings" title={t('noFields')} text={t('noFieldsText')} />}>
    <form class="settings-form" onSubmit={event => { event.preventDefault(); void form.save(); }}>
      <For each={fields()} keyed={field => field.key}>{field => <Show when={controlOf(field()) === 'secret'} fallback={
        <FieldControl field={field()} stored={stored(field().key)} draft={draft(field())} problem={state().problems[field().key]} disabled={state().saving}
          onEdit={draft => form.edit(field().key, draft)} />}>
        <SecretField field={field()} status={loaded().settings?.secrets[field().key] ?? field().secretStatus ?? undefined} typed={state().secrets[field().key] ?? ''}
          replacing={!!state().replacing[field().key]} problem={state().problems[field().key]} disabled={state().saving}
          onType={value => form.typeSecret(field().key, value)} onReplace={on => form.replace(field().key, on)}
          onClear={() => { clearing = field(); sheet.show('clear'); }} />
      </Show>}</For>
      <Show when={state().test}>{result => <TestResult result={result()} />}</Show>
      <Show when={state().testFailure}>{failure => <div class="result warning" role="alert"><Icon name="info" /><span>{failureTitle(failure())}</span></div>}</Show>
      <Show when={state().failure}>{failure => <div class="result warning" role="alert"><Icon name="info" /><span>{failureTitle(failure())}<Show when={failureText(failure())}><small>{failureText(failure())}</small></Show></span></div>}</Show>
      <Show when={state().saved && !dirty()}><p class="saved" role="status">{t('saved')}</p></Show>
      <div class="panel-actions form-actions">
        <button type="submit" class="btn primary grow" disabled={!dirty() || state().saving} aria-busy={state().saving ? 'true' : undefined}>
          <Show when={state().saving} fallback={t('save')}><Spinner />{t('saving')}</Show>
        </button>
        <Show when={target}>
          <button type="button" class="btn secondary grow" disabled={state().testing || state().saving} aria-busy={state().testing ? 'true' : undefined} onClick={() => void form.test(target)}>
            <Show when={state().testing} fallback={t('check')}><Spinner />{t('checking')}</Show>
          </button>
        </Show>
      </div>
      <Show when={state().test && dirty()}><p class="field-caption">{t('testStored')}</p></Show>
    </form>
    <Show when={sheet.open() === 'clear'}>
      <ConfirmSheet title={t('clearSecretTitle')} text={fill(t('clearSecretText'), { name: clearing ? local(clearing.label, language()) : '' })} action={t('secretClear')} onClose={sheet.close}
        onConfirm={() => { const field = clearing; sheet.close(); if (field) void form.clearSecret(field.key); }} />
    </Show>
  </Show>;
}

export default function SectionScreen(props: { sectionId: string }) {
  // Read once on purpose: the shell remounts the screen for another path.
  const sectionId = untrack(() => props.sectionId);
  const settings = settingsController();
  const state = useController(settings);
  onSettled(() => { settings.start(); });
  const section = () => state().sections.find(item => item.id === sectionId);
  const title = () => section() ? local(section()!.label, language()) : t('settings');
  return <>
    <Header back title={title()} />
    <Switch>
      <Match when={!state().settings && state().failure}>{failure => <StateBlock error title={t('settingsFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void settings.load()} />}</Match>
      <Match when={!state().settings}><Busy label={t('loading')} /></Match>
      <Match when={!section()}><StateBlock icon="settings" title={t('noSection')} /></Match>
      <Match when={sectionId === 'SYNC'}><SyncPanel /><Show when={state().fields.some(field => field.section === sectionId)}><Form sectionId={sectionId} /></Show></Match>
      <Match when={true}><Form sectionId={sectionId} /></Match>
    </Switch>
  </>;
}
