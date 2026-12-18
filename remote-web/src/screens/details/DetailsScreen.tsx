import { For, Match, onSettled, Show, Switch, untrack } from 'solid-js';
import Artwork from '../../components/Artwork';
import Busy, { Spinner } from '../../components/Busy';
import { SeasonChips } from '../../components/Chips';
import EpisodeRow from '../../components/EpisodeRow';
import { failureText, failureTitle } from '../../components/failure';
import { dayMonth, duration, fill, hyphenate, rating, watchOf } from '../../components/format';
import Header from '../../components/Header';
import Icon from '../../components/Icon';
import { go, launcher } from '../../components/navigate';
import { NOW_PATH, releasesPath } from '../../components/paths';
import PosterGrid from '../../components/PosterGrid';
import { api, cache } from '../../components/session';
import { useController } from '../../components/solid';
import StateBlock from '../../components/StateBlock';
import { cached } from '../../components/store';
import { Ring } from '../../components/WatchBadge';
import { language, t } from '../../i18n';
import type { EpisodeRef, MediaDetails } from '../../protocol/v1';
import { seasonName } from '../../components/season';
import { DetailsController, orderSeasons } from './logic';
import './details.css';

export default function DetailsScreen(props: { mediaKey: string }) {
  // Read once on purpose: the shell remounts the screen for another path.
  const mediaKey = untrack(() => props.mediaKey);
  const controller = cached(cache, `details:${mediaKey}`, () => new DetailsController(api, mediaKey));
  const state = useController(controller);
  const launch = useController(launcher);
  onSettled(() => { void controller.load(); });
  const play = (episode?: EpisodeRef) => void launcher.run(episode ? `episode:${episode.season}:${episode.episode}` : 'auto', async alive => {
    await api.send('play.auto', episode ? { mediaKey: controller.mediaKey, episode } : { mediaKey: controller.mediaKey });
    if (alive()) go(NOW_PATH);
  });
  const watch = () => watchOf(state().details?.media.progress);
  const meta = (details: MediaDetails) => [
    t(details.media.type === 'movie' ? 'movie' : 'show'), details.genres[0],
    details.durationMs ? duration(details.durationMs, language()) : null, details.media.year,
  ].filter(Boolean).join(' · ');
  const episodes = () => { const season = state().season; return season === null ? undefined : state().episodes[season]; };
  return <Show when={state().details} fallback={<>
    <Header back />
    <Show when={state().failure} fallback={<Busy label={t('openingTitle')} />}>
      {failure => <StateBlock error title={t('titleFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => void controller.load()} />}
    </Show>
  </>}>
    {details => <article class="details">
      <div class="backdrop"><Artwork url={details().backdropUrl} eager /></div>
      <Header back overlay />
      <div class="details-body">
        <h1 lang={language()}>{hyphenate(details().media.title)}</h1>
        <div class="meta">{meta(details())}</div>
        <Show when={details().imdbRating || details().tmdbRating}>
          <div class="ratings">
            <Show when={details().imdbRating}>{value => <span class="rating imdb" role="img" aria-label={`IMDb ${rating(value())}`}><b>IMDb</b><span>{rating(value())}</span></span>}</Show>
            <Show when={details().tmdbRating}>{value => <span class="rating tmdb" role="img" aria-label={`TMDB ${rating(value())}`}><b>TMDB</b><span>{rating(value())}</span></span>}</Show>
          </div>
        </Show>
        <Switch>
          <Match when={watch().state === 'watched'}>
            <div class="watch-line done"><Icon name="check" />{(() => { const value = watch(); return value.state === 'watched' && value.at ? fill(t('watchedOn'), { date: dayMonth(value.at, language()) }) : t('watched'); })()}</div>
          </Match>
          <Match when={(() => { const value = watch(); return value.state === 'progress' && value.remainingMs ? value : null; })()}>
            {value => <div class="watch-line"><Ring fraction={value().fraction} />{fill(t('remaining'), { time: duration(value().remainingMs!, language()) })}</div>}
          </Match>
        </Switch>
        <button type="button" class="btn primary wide" disabled={launch().busy !== null} aria-busy={launch().busy === 'auto' ? 'true' : undefined} onClick={() => play()}>
          <Show when={launch().busy === 'auto'} fallback={<><Icon name="now" filled />{t(watch().state === 'progress' ? 'continueOnTv' : 'watchOnTv')}</>}><Spinner />{t('sending')}</Show>
        </button>
        <div class="actions">
          <button type="button" class="btn secondary grow" onClick={() => go(releasesPath(controller.mediaKey))}><Icon name="searchPlus" />{t('pickRelease')}</button>
          <button type="button" class={['btn', 'secondary', 'round', { on: details().favorite }]} disabled={state().favoritePending}
            aria-pressed={details().favorite ? 'true' : 'false'} aria-label={t(details().favorite ? 'removeFavorite' : 'addFavorite')} onClick={() => void controller.toggleFavorite()}>
            <Icon name={details().favorite ? 'favorited' : 'favorite'} />
          </button>
        </div>
        <Show when={state().favoriteFailure}>{failure => <p class="inline-error" role="alert">{failureTitle(failure())}</p>}</Show>
        <p class="note">{t('autoPickNote')}</p>
        <Show when={details().overview}><p class="overview" lang={language()}>{details().overview}</p></Show>
        <Show when={details().media.type === 'tv' && details().seasons.length}>
          <section class="seasons">
            <SeasonChips seasons={orderSeasons(details().seasons)} selected={state().season} label={seasonName} onSelect={season => controller.selectSeason(season)} />
            <Show when={episodes()} fallback={
              <Show when={state().episodesFailure} fallback={<Busy label={t('loading')} />}>
                {failure => <StateBlock error title={t('episodesFailed')} text={failureText(failure()) ?? failureTitle(failure())} action={t('retry')} onAction={() => controller.selectSeason(state().season!)} />}
              </Show>}>
              {list => <div class="episode-list">
                <For each={list()} keyed={episode => episode.ref.episode} fallback={<StateBlock icon="film" title={t('noEpisodes')} />}>{episode => <EpisodeRow
                  title={`${episode().ref.episode}. ${episode().title}`} stillUrl={episode().stillUrl} durationMs={episode().durationMs} progress={episode().progress}
                  busy={launch().busy === `episode:${episode().ref.season}:${episode().ref.episode}`} disabled={launch().busy !== null} onPlay={() => play(episode().ref)} />}</For>
              </div>}
            </Show>
          </section>
        </Show>
        <Show when={details().similar.length}>
          <h2>{t('similar')}</h2>
          <PosterGrid items={details().similar} />
        </Show>
      </div>
    </article>}
  </Show>;
}
