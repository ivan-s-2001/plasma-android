import { createSignal, For, Match, onSettled, Show, Switch } from 'solid-js';
import Busy, { Spinner } from '../../components/Busy';
import ConfirmSheet from '../../components/ConfirmSheet';
import { failureText, failureTitle } from '../../components/failure';
import { fill } from '../../components/format';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import Panel from '../../components/Panel';
import { go } from '../../components/navigate';
import Sheet from '../../components/Sheet';
import { useSheet } from '../../components/sheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { language, t } from '../../i18n';
import type { SearchServerView } from '../../protocol/v1';
import { searchAddPath } from '../../components/paths';
import { settingsController } from '../settings/session';
import { local, REASONS } from '../settings/fields';
import { searchServersController } from './session';
import { type ServerCheck } from './logic';
import './search-servers.css';

/** The queue card of one server: what it is, its last check and the actions (design system 8.16, 8.21 B). */
export function ServerCard(props: { server: SearchServerView; total: number; onClose: () => void; onDelete: () => void }) {
  const controller = searchServersController();
  const state = useController(controller);
  const server = () => props.server;
  const check = (): ServerCheck | undefined => state().checks[server().id];
  const checkFailure = () => state().checkFailures[server().id];
  const pinned = () => state().sourceId === server().id;
  const first = () => server().position === 0;
  const last = () => server().position === props.total - 1;
  const busy = () => state().busy || state().checking;
  const act = (run: () => Promise<unknown>) => { if (!busy()) void run(); };
  const status = () => {
    const failure = checkFailure();
    if (failure) return { kind: 'warning', text: failureTitle(failure), small: failureText(failure) ?? undefined };
    const current = check();
    if (!current) return { kind: 'warning', text: t('serverNotChecked'), small: undefined };
    const message = current.message ? local(current.message, language()) : null;
    const details = [message, current.latencyMs != null ? fill(t('latency'), { n: current.latencyMs }) : null].filter(Boolean);
    return current.reason === 'ok'
      ? { kind: 'success', text: t('reasonOk'), small: details.join(' · ') || undefined }
      : { kind: 'warning', text: t(REASONS[current.reason]), small: details.join(' · ') || undefined };
  };
  return <Panel title={server().name} onClose={props.onClose}>
    <p class="panel-text">{fill(t('serverCardCaption'), {
      type: server().serverType === 'JACRED' ? 'JacRed' : 'Jackett',
      kind: t(server().builtin ? 'serverBuiltin' : 'serverOwn'),
      position: server().position + 1, total: props.total,
    })}</p>
    <div class={['result', status().kind]} role="status"><Icon name={status().kind === 'success' ? 'check' : 'info'} /><span>{status().text}<Show when={status().small}><small>{status().small}</small></Show></span></div>
    <div class="panel-rows">
      <button type="button" class="sheet-row" disabled={busy()} onClick={() => act(() => controller.test(server()))}>
        <span>{t('checkNow')}</span><Show when={state().checking}><Spinner /></Show>
      </button>
      <button type="button" class="sheet-row" disabled={busy() || !server().enabled} onClick={() => act(() => controller.select(pinned() ? null : server().id))}>
        <span>{t(pinned() ? 'unpin' : 'alwaysUse')}</span>
      </button>
      <button type="button" class="sheet-row" disabled={busy() || first()} onClick={() => act(() => controller.move(server(), -1))}>
        <span>{t('moveUp')}{first() ? ` · ${t('alreadyFirst')}` : ''}</span>
      </button>
      <button type="button" class="sheet-row" disabled={busy() || last()} onClick={() => act(() => controller.move(server(), 1))}>
        <span>{t('moveDown')}{last() ? ` · ${t('alreadyLast')}` : ''}</span>
      </button>
      <button type="button" class="toggle-row" role="switch" aria-checked={server().enabled ? 'true' : 'false'} disabled={busy()}
        onClick={() => act(() => controller.setEnabled(server(), !server().enabled))}>
        <span>{t('enabledSwitch')}</span><span class="toggle" aria-hidden="true" />
      </button>
      <Show when={!server().builtin}>
        <button type="button" class="sheet-row danger" aria-haspopup="dialog" onClick={props.onDelete}><span>{t('remove')}</span></button>
      </Show>
    </div>
    <Show when={state().failure}><div class="result warning" role="alert"><Icon name="info" /><span>{failureTitle(state().failure!)}<Show when={failureText(state().failure!)}><small>{failureText(state().failure!)}</small></Show></span></div></Show>
  </Panel>;
}

export default function SearchServersScreen() {
  const controller = searchServersController();
  const state = useController(controller);
  const settings = settingsController();
  const settingsState = useController(settings);
  const sheet = useSheet<'card' | 'pick' | 'delete'>();
  const [cardId, setCardId] = createSignal<string | null>(null);
  const card = () => state().servers.find(item => item.id === cardId()) ?? null;
  onSettled(() => { controller.start(); settings.start(); });
  const title = () => {
    const section = settingsState().sections.find(item => item.id === 'SEARCH');
    return section ? local(section.label, language()) : t('searchSection');
  };
  const pinnedName = () => state().servers.find(item => item.id === state().sourceId)?.name ?? null;
  const statusLine = (server: SearchServerView) => {
    if (!server.enabled) return <span class="server-status off">{t('serverOff')}</span>;
    const failure = state().checkFailures[server.id];
    if (failure) return <span class="server-status bad">{failureTitle(failure)}</span>;
    const check = state().checks[server.id];
    if (!check) return null;
    return check.reason === 'ok'
      ? <span class="server-status good">{t('reasonOk')}{check.latencyMs != null ? ` · ${fill(t('latency'), { n: check.latencyMs })}` : ''}</span>
      : <span class="server-status bad">{t(REASONS[check.reason])}</span>;
  };
  return <>
    <Header back title={title()} />
    <div class="servers">
      <div class="segment" role="group" aria-label={t('sourceLabel')}>
        <button type="button" class={{ on: !state().sourceId }} aria-pressed={!state().sourceId ? 'true' : 'false'} disabled={state().busy}
          onClick={() => { if (state().sourceId) void controller.select(null); }}>{t('autoSource')}</button>
        <button type="button" class={{ on: !!state().sourceId }} aria-pressed={state().sourceId ? 'true' : 'false'} disabled={state().busy}
          onClick={() => { if (!state().sourceId) sheet.show('pick'); }}>{t('modeOne')}</button>
      </div>
      <p class="mode-hint">{state().sourceId && pinnedName() ? fill(t('modePinnedHint'), { name: pinnedName()! }) : t('modeAutoHint')}</p>
      <Switch>
        <Match when={!state().servers.length && state().loading}><Busy label={t('loading')} /></Match>
        <Match when={!state().servers.length && state().failure}>{failure => <StateBlock error title={t('serversFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.load()} />}</Match>
        <Match when={!state().servers.length}><StateBlock icon="search" title={t('serversEmpty')} text={t('serversEmptyText')} /></Match>
        <Match when={true}>
          <ul class="server-list">
            <For each={state().servers} keyed={server => server.id}>{(server, index) => <li>
              <button type="button" class="server-row" aria-haspopup="dialog" onClick={() => { setCardId(server().id); sheet.show('card'); }}>
                <span class="server-position">{index() + 1}</span>
                <span class="server-text">
                  <span class="server-name">{server().name}
                    <Show when={server().id === state().sourceId}><span class="badge">{t('serverNow')}</span></Show>
                  </span>
                  {statusLine(server())}
                </span>
                <Icon name="right" class="server-chevron" />
              </button>
            </li>}</For>
          </ul>
        </Match>
      </Switch>
      <Show when={state().failure && state().servers.length}><div class="result warning" role="alert"><Icon name="info" /><span>{failureTitle(state().failure!)}<Show when={failureText(state().failure!)}><small>{failureText(state().failure!)}</small></Show></span></div></Show>
      <div class="server-actions">
        <button type="button" class="btn primary grow" onClick={() => go(searchAddPath)}><Icon name="searchPlus" />{t('addServer')}</button>
        <button type="button" class="btn secondary grow" disabled={state().checking || state().busy || !state().servers.length} aria-busy={state().checking ? 'true' : undefined}
          onClick={() => void controller.checkAll()}>
          <Show when={state().checking} fallback={t('checkAll')}><Spinner />{t('checking')}</Show>
        </button>
      </div>
    </div>
    <Show when={sheet.open() === 'pick'}>
      <Sheet title={t('modeOne')} selected={state().sourceId ?? ''} onClose={sheet.close}
        options={state().servers.filter(server => server.enabled).map(server => ({ id: server.id, label: server.name }))}
        onSelect={id => { void controller.select(id); sheet.close(); }} />
    </Show>
    <Show when={sheet.open() === 'card' && card()}>{current => <ServerCard server={current()} total={state().servers.length}
      onClose={sheet.close} onDelete={() => sheet.swap('delete')} />}</Show>
    <Show when={sheet.open() === 'delete' && card()}>{current => <ConfirmSheet title={fill(t('deleteServerTitle'), { name: current().name })} text={t('deleteServerText')}
      action={t('remove')} onClose={sheet.close} onConfirm={() => { const server = current(); sheet.close(); void controller.remove(server); }} />}</Show>
  </>;
}
