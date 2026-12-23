import { For, createEffect } from 'solid-js';
import { FixtureItem, resolveUrl } from '../data';
import { log } from '../bridge';

export const DETAILS_BUTTONS = ['Смотреть', 'Трейлер', 'В избранное'];

interface Props {
  item: FixtureItem;
  baseUrl: string;
  focusIdx: () => number;
  setFocusIdx: (n: number) => void;
  onWatch: () => void;
}

export function Details(props: Props) {
  let readyLogged = false;

  // READY details <itemId> — после отрисовки экрана (CONTRACT §4).
  createEffect(() => props.item, () => {
    if (readyLogged) return;
    readyLogged = true;
    requestAnimationFrame(() => log(`READY details ${props.item.id}`));
  });

  return (
    <div class="details">
      {/* макет details-movie.html: backdrop прижат к правому краю (680 dp, весь экран),
          левый и нижний скримы, виньетка рельса; контент поверх скримов. */}
      <img class="details-backdrop" src={resolveUrl(props.baseUrl, props.item.backdrop)} width="1280" height="720" decoding="async" alt="" />
      <div class="details-scrim-h" aria-hidden="true" />
      <div class="details-scrim-v" aria-hidden="true" />
      <div class="details-content">
        <h1 class="details-title">{props.item.title}</h1>
        <div class="details-meta">{props.item.year} · рейтинг {props.item.rating.toFixed(1)}</div>
        <p class="details-overview">{props.item.overview}</p>
        <div class="details-actions">
          <For each={DETAILS_BUTTONS}>
            {(label, i) => (
              <button
                type="button"
                class={[
                  'details-btn',
                  i() === 0 ? 'primary' : '',
                  props.focusIdx() === i() ? 'focused' : '',
                ].join(' ')}
                onClick={() => {
                  props.setFocusIdx(i());
                  if (i() === 0) props.onWatch();
                }}
              >
                {label}
              </button>
            )}
          </For>
        </div>
      </div>
      <div class="details-rail-scrim" aria-hidden="true" />
    </div>
  );
}