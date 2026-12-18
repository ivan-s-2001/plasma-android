import { For, Show } from 'solid-js';
import { language } from '../i18n';
import type { MediaSummary } from '../protocol/v1';
import Artwork from './Artwork';
import { hyphenate, rating, watchOf } from './format';
import Link from './Link';
import { detailsPath } from './paths';
import WatchBadge from './WatchBadge';

function PosterCard(props: { item: MediaSummary; rated?: boolean }) {
  const caption = () => [props.item.year, props.rated && props.item.tmdbRating ? `TMDB ${rating(props.item.tmdbRating)}` : null].filter(Boolean).join(' · ');
  return <Link href={detailsPath(props.item.mediaKey)} class="card">
    <span class="poster"><Artwork url={props.item.posterUrl} /><WatchBadge watch={watchOf(props.item.progress)} /></span>
    <span class="card-title" lang={language()}>{hyphenate(props.item.title)}</span>
    <Show when={caption()}><span class="card-caption">{caption()}</span></Show>
  </Link>;
}

export default function PosterGrid(props: { items: MediaSummary[]; rated?: boolean }) {
  return <div class="grid"><For each={props.items} keyed={item => item.mediaKey}>{item => <PosterCard item={item()} rated={props.rated} />}</For></div>;
}
