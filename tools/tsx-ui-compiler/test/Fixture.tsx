// Тестовая фикстура компилятора (раздел 8.1): nullable-поле, ветви снимка,
// слот списка с ключом, событие порта, токены и derived.
// Задача 199e: размещение и отступы слотов (Column/Text), видимый скрим,
// зазор и отступ списков, dwell/crossfade героя — оба целевых отображения
// покрываются золотыми. Булево свойство скрима — сравнение варианта: в слоте
// списка сужение типа недоступно (проверено: tsrs не сужает в замыканиях).
import type { CardUi, FixturePort, FixtureUi } from '@plasma/schema';
import { Backdrop, Column, ContentState, Focusable, Image, LazyColumn, LazyRow, Scrim, Text } from '@plasma/ui';

interface FixtureProps {
  readonly state: FixtureUi;
  readonly items: CardUi[];
  readonly title: string;
  readonly actions: FixturePort;
}

export function Fixture(p: FixtureProps) {
  const empty = derived(() => p.items.length === 0);
  if (empty.value) {
    return null;
  }
  if (p.state.kind === 'error') {
    return <ContentState phase="error" message={p.state.message} onRetry={() => p.actions.retry()}/>;
  }
  return (
    <Column gap={tokens.space.x3} align="topStart" width={tokens.size.heroTextWidth} paddingStart={tokens.space.contentStart} paddingTop={tokens.size.heroTextTop}>
      <Text value={p.title} style={tokens.type.rowTitle} maxLines={1}/>
      <LazyRow id="feed" items={p.items} keyBy="id" gap={tokens.size.posterGap} paddingEnd={tokens.space.x8}>
        {(item: CardUi) => (
          <Focusable focusId={item.id} onPress={() => p.actions.open(item.id)}>
            <Image asset={item.poster} alt="" size={tokens.image.poster} placeholder="skeleton" fade={tokens.motion.fast}/>
            <Scrim preset="cardCaption" visible={p.state.kind === 'ready'}/>
            <Text value={item.title} style={tokens.type.posterTitle} maxLines={2} align="bottomCenter" padding={tokens.space.x2}/>
            <Backdrop asset={item.poster} preset="hero" fade={tokens.motion.fast} dwell={tokens.motion.heroDwell} crossfade={tokens.motion.heroFade}/>
          </Focusable>
        )}
      </LazyRow>
      <LazyColumn id="stack" items={p.items} keyBy="id" scrollTo={0}>
        {(item: CardUi) => (
          <Focusable focusId={item.id} onPress={() => p.actions.open(item.id)}>
            <Text value={item.title} style={tokens.type.rowTitle} maxLines={1}/>
          </Focusable>
        )}
      </LazyColumn>
    </Column>
  );
}