import { For, onSettled, Show } from 'solid-js';
import Busy from '../../components/Busy';
import { failureText, failureTitle } from '../../components/failure';
import { fill } from '../../components/format';
import Header from '../../components/Header';
import Icon, { type IconName } from '../../components/Icon';
import Link from '../../components/Link';
import { settingsPath } from '../../components/paths';
import { openProfile } from '../../components/profileSheet';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { language, setLanguage, t } from '../../i18n';
import { remoteState } from '../../remote';
import { local, sectionSubtitle } from './fields';
import { settingsController } from './session';
import './settings.css';

/** Pictures only; which sections exist and their order come from the TV. */
const icons: Record<string, IconName> = { CATALOG: 'film', SEARCH: 'searchPlus', TORRSERVER: 'server', PLAYBACK: 'playCircle', SYNC: 'sync', INTERFACE: 'display' };

export default function SettingsScreen() {
  const controller = settingsController();
  const state = useController(controller);
  onSettled(() => { controller.start(); });
  const profile = () => remoteState().snapshot?.profile;
  const profilesLine = () => {
    const current = profile()?.profiles.find(item => item.id === profile()?.activeId);
    const count = profile()?.profiles.length ?? 0;
    return current ? fill(t('profilesLine'), { n: count, name: current.name }) : String(count);
  };
  return <>
    <Header title={t('settings')} />
    <Show when={remoteState().status === 'offline'}><p class="network">{t('network')}</p></Show>
    <div class="settings-list">
      <ul>
        {/* Switching only; profiles are created and edited on the TV. */}
        <li><button type="button" class="section-row" aria-haspopup="dialog" onClick={openProfile}>
          <Icon name="user" class="section-icon" />
          <span class="section-text"><span>{t('profiles')}</span><small>{profilesLine()}</small></span>
          <Icon name="right" class="section-chevron" />
        </button></li>
        <For each={state().sections} keyed={section => section.id}>{section => {
          const subtitle = () => { const settings = state().settings; return settings ? sectionSubtitle(section(), state().fields, settings, remoteState().snapshot?.connections, language()) : null; };
          return <li><Link class="section-row" href={settingsPath(section().id)}>
            <Icon name={icons[section().id] ?? 'settings'} class="section-icon" />
            <span class="section-text"><span>{local(section().label, language())}</span>
              <Show when={subtitle()}>{line => <small class={{ warning: line().warning }}>{line().text}</small>}</Show></span>
            <Icon name="right" class="section-chevron" />
          </Link></li>;
        }}</For>
      </ul>
      <Show when={!state().settings}>
        <Show when={state().failure} fallback={<Busy label={t('loading')} />}>
          {failure => <StateBlock error title={t('settingsFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.load()} />}
        </Show>
      </Show>
      <p class="footnote">{t('remoteOnlyOnTv')}</p>
      {/* The language of this phone, separate from the TV. */}
      <label class="language">{t('language')} <select value={language()} onChange={event => setLanguage(event.currentTarget.value as 'ru' | 'en')}><option value="ru">Русский</option><option value="en">English</option></select></label>
    </div>
  </>;
}
