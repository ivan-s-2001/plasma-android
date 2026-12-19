// Home на ограниченном TSX (раздел 3 исследования tsx-ui-compiler).
// Задача 199e: раскладка из токенов и CONTRACT §3 — блок героя с размещением,
// шириной и отступами макета; ряды с верхним смещением и зазором; подпись
// карточки BottomCenter; виньетка рельса и затемнение меню через visible;
// кроссфейд героя после dwell. Магических чисел нет: все значения в токенах.
import type { CardUi, HomePort, HomeUi, RowUi, SectionUi } from '@plasma/schema';
import {
  Backdrop,
  Column,
  ContentState,
  Focusable,
  Image,
  LazyColumn,
  LazyRow,
  NavRail,
  Scrim,
  Screen,
  Text,
} from '@plasma/ui';

interface HomeProps {
  readonly snapshot: HomeUi;
  readonly section: SectionUi;
  readonly actions: HomePort;
}

export function Home(p: HomeProps) {
  if (p.snapshot.kind === 'loading') {
    return <ContentState phase="loading"/>;
  }
  if (p.snapshot.kind === 'error') {
    return <ContentState phase="error" message={p.snapshot.message} onRetry={() => p.actions.retry()}/>;
  }
  if (p.snapshot.kind === 'empty') {
    return <ContentState phase="empty" message={p.snapshot.message}/>;
  }
  return (
    <Screen id="home">
      {/* Backdrop FULL-BLEED за всем экраном (CONTRACT §3); скелетон до декодирования;
          кроссфейд 250 мс после dwell 250 мс при смене героя (макет, CONTRACT §3.1). */}
      <Backdrop asset={p.snapshot.hero.backdrop} preset="hero" fade={tokens.motion.fast} dwell={tokens.motion.heroDwell} crossfade={tokens.motion.heroFade}/>
      {/* Два градиентных скрима поверх героя (CONTRACT §3, значения в генерируемом CSS). */}
      <Scrim preset="heroLeft"/>
      <Scrim preset="heroBottom"/>
      {/* Hero-текст: размещение макета — слева 112 dp, сверху 64 dp, ширина 520 dp;
          зазоры 8/16 dp как в макете (внешний 8, мета+описание 16). */}
      <Column gap={tokens.space.x2} align="topStart" width={tokens.size.heroTextWidth} paddingStart={tokens.space.contentStart} paddingTop={tokens.size.heroTextTop}>
        <Text value={p.snapshot.hero.title} style={tokens.type.heroTitle} maxLines={2}/>
        <Column gap={tokens.space.x4}>
          <Text value={p.snapshot.hero.meta} style={tokens.type.heroMeta} maxLines={1}/>
          <Text value={p.snapshot.hero.overview} style={tokens.type.heroOverview} maxLines={3}/>
        </Column>
      </Column>
      {/* 8 рядов, виртуализация — примитив LazyColumn; смещение сверху 270 dp,
          слева 112 dp, снизу 32 dp, зазор рядов 32 dp — токены. */}
      <LazyColumn id="rows" items={p.snapshot.rows} keyBy="id" paddingTop={tokens.size.rowsTop} paddingStart={tokens.space.contentStart} paddingBottom={tokens.space.x8} gap={tokens.size.rowGap} scrollTo={p.snapshot.focusRow}>
        {(row: RowUi) => (
          <Column gap={tokens.space.x3}>
            <Text value={row.title} style={tokens.type.rowTitle} maxLines={1}/>
            {/* 40 карточек в ряду, виртуализация — примитив LazyRow. */}
            <LazyRow id={row.id} items={row.cards} keyBy="id" gap={tokens.size.posterGap} paddingEnd={tokens.space.x8}>
              {(card: CardUi) => (
                <Focusable focusId={card.id} onPress={() => p.actions.open(card.id)}>
                  <Image asset={card.poster} alt="" size={tokens.image.poster} placeholder="skeleton" fade={tokens.motion.fast}/>
                  <Scrim preset="cardCaption"/>
                  <Text value={card.title} style={tokens.type.posterTitle} maxLines={3} align="bottomCenter" padding={tokens.space.x2}/>
                </Focusable>
              )}
            </LazyRow>
          </Column>
        )}
      </LazyColumn>
      {/* Виньетка рельса или полноэкранное затемнение при раскрытом меню (макет). */}
      <Scrim preset="menu" visible={p.snapshot.menuOpen}/>
      <Scrim preset="rail" visible={!p.snapshot.menuOpen}/>
      {/* Рельс: выбранная секция приходит из ядра, OK — действие порта; кольцо —
          на реальном фокусе (макет: кольцо при раскрытом меню). */}
      <NavRail selected={p.section} onSelect={() => p.actions.navigate(p.section)}/>
    </Screen>
  );
}