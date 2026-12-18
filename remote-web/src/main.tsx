// Global styles come first so that the screen styles can refine them.
import './tokens.css';
import './style.css';
import './components/ui.css';
import { render } from '@solidjs/web';
import { createEffect, createMemo, Match, onSettled, Show, Switch } from 'solid-js';
import { remote as client, remoteState as state } from './remote';
import { currentRoute } from './router';
import { language, t } from './i18n';
import { CommandFailure } from './components/api';
import Busy from './components/Busy';
import Header from './components/Header';
import NavBar from './components/NavBar';
import { launcher } from './components/navigate';
import { openProfile } from './components/profileSheet';
import { screenOf, type Screen } from './components/paths';
import { useController } from './components/solid';
import StateBlock from './components/StateBlock';
import Toast from './components/Toast';
import DetailsScreen from './screens/details/DetailsScreen';
import EpisodesScreen from './screens/episodes/EpisodesScreen';
import PairScreen from './screens/pair/PairScreen';
import { boot, pairing } from './screens/pair/session';
import MineScreen from './screens/mine/MineScreen';
import NowScreen from './screens/now/NowScreen';
import ProfileHost from './screens/profile/ProfileSheet';
import ReleasesScreen from './screens/releases/ReleasesScreen';
import SearchScreen from './screens/search/SearchScreen';
import AddServerScreen from './screens/search-servers/AddServerScreen';
import SearchServersScreen from './screens/search-servers/SearchServersScreen';
import { forgetDrafts, keepDraftsFor } from './screens/settings/drafts';
import SectionScreen from './screens/settings/SectionScreen';
import SettingsScreen from './screens/settings/SettingsScreen';

function CurrentScreen(props: { screen: Screen }) {
  return <Switch>
    <Match when={props.screen.name === 'search'}><SearchScreen /></Match>
    <Match when={props.screen.name === 'details' && props.screen}>{screen => <DetailsScreen mediaKey={screen().mediaKey} />}</Match>
    <Match when={props.screen.name === 'releases' && props.screen}>{screen => <ReleasesScreen mediaKey={screen().mediaKey} />}</Match>
    <Match when={props.screen.name === 'episodes' && props.screen}>{screen => <EpisodesScreen mediaKey={screen().mediaKey} sourceId={screen().sourceId} releaseId={screen().releaseId} />}</Match>
    <Match when={currentRoute().tab === 'now'}><NowScreen /></Match>
    <Match when={currentRoute().tab === 'mine'}><MineScreen /></Match>
    {/* The search-server queue is its own screen inside the SEARCH section (A22). */}
    <Match when={sectionPath().section === 'SEARCH' && sectionPath().sub === 'add'}><AddServerScreen /></Match>
    <Match when={sectionPath().section === 'SEARCH'}><SearchServersScreen /></Match>
    <Match when={sectionPath().section} keyed>{id => <SectionScreen sectionId={id} />}</Match>
    <Match when={true}><SettingsScreen /></Match>
  </Switch>;
}
/** The open settings section and its nested screen, empty for the list and for other tabs. */
function sectionPath() {
  const route = currentRoute();
  if (route.tab !== 'settings' || !route.nested) return { section: '', sub: '' };
  try {
    const parts = route.nested.split('/').map(decodeURIComponent);
    return { section: parts[0] ?? '', sub: parts.slice(1).join('/') };
  } catch { return { section: '', sub: '' }; }
}

function App() {
  onSettled(() => { document.documentElement.lang = language(); return boot(); });
  const pair = useController(pairing);
  const path = createMemo(() => `${currentRoute().tab}/${currentRoute().nested}`);
  // A new key remounts the screen: another path, another profile or a restarted TV (empty cache).
  const key = createMemo(() => {
    const snapshot = state().snapshot;
    return snapshot ? [snapshot.epoch, snapshot.profile.activeId, snapshot.profile.revision, path()].join('|') : '';
  });
  const entering = () => pair().byQr;
  // Any remount (path, profile, restarted TV, pairing, QR entry) abandons a pending launch.
  const mounted = createMemo(() => entering() || state().status === 'pairing' ? '' : key());
  createEffect(() => ({ screen: mounted(), profile: state().snapshot?.profile.revision }), (next, previous) => {
    // This runs on every TV event; the events of a launch itself arrive before its answer.
    if (previous && previous.screen === next.screen && previous.profile === next.profile) return;
    const switched = previous?.profile !== undefined && next.profile !== undefined && next.profile !== previous.profile;
    launcher.abandon(switched ? new CommandFailure('PROFILE_CHANGED') : undefined);
  });
  // Unsaved settings belong to one profile of one pairing.
  createEffect(() => ({ status: state().status, profile: state().snapshot?.profile.activeId }), ({ status, profile }) => {
    if (status === 'pairing') forgetDrafts(); else keepDraftsFor(profile);
  });
  // Data of a profile has nowhere to come from while the TV shows the profile picker.
  const needsProfile = () => !state().snapshot?.profile.activeId && (currentRoute().tab === 'search' || currentRoute().tab === 'mine');
  return <Switch>
    <Match when={!entering() && state().status === 'pairing'}><PairScreen /></Match>
    <Match when={true}>
      <div class="shell">
        <main class="screen">
          <Show when={!entering() && key()} keyed fallback={
            <Show when={!entering() && state().status === 'offline'} fallback={<Busy label={t('connectingTv')} />}>
              <StateBlock error title={t('noConnectionTitle')} text={t('network')} action={t('retry')} onAction={() => void client.start()} />
            </Show>
          }>
            {_ => <Show when={!needsProfile()} fallback={
              <><Header title={t(currentRoute().tab)} /><StateBlock title={t('noProfileTitle')} text={t('noProfileText')} action={t('chooseProfile')} onAction={openProfile} /></>
            }>
              <CurrentScreen screen={screenOf(currentRoute())} />
            </Show>}
          </Show>
        </main>
        <NavBar />
        <Toast />
        <ProfileHost />
      </div>
    </Match>
  </Switch>;
}
render(() => <App />, document.getElementById('app')!);
