import 'dart:async';

// Keep the SDK-bundled Material widgets for this pinned Flutter experiment.
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'shared.dart';

const _heroHeight = 260.0;
const _rowHeight = 285.0;
const _railWidth = 80.0;
const _contentStart = 112.0;
const _posterWidth = 150.0;
const _posterHeight = 225.0;
const _posterGap = 16.0;
const _posterStride = _posterWidth + _posterGap;
const _gutter = _contentStart - _railWidth;

class HomeSkeleton extends StatelessWidget {
  const HomeSkeleton({super.key});

  @override
  Widget build(BuildContext context) => Material(
    color: canvas,
    child: Shimmer(
      child: ClipRect(
        child: Stack(
          children: [
            const Positioned(
              left: 24,
              width: 32,
              top: 32,
              bottom: 32,
              child: ColoredBox(color: surface),
            ),
            const Positioned(
              left: _contentStart,
              right: 0,
              top: 0,
              height: _heroHeight,
              child: ColoredBox(color: surface),
            ),
            Positioned(
              left: _contentStart,
              right: 0,
              top: _heroHeight + 32,
              height: _posterHeight,
              child: ListView.separated(
                physics: const NeverScrollableScrollPhysics(),
                scrollDirection: Axis.horizontal,
                itemBuilder: (context, index) => const SizedBox(
                  width: _posterWidth,
                  child: ColoredBox(color: surface),
                ),
                separatorBuilder: (context, index) =>
                    const SizedBox(width: _posterGap),
                itemCount: 40,
              ),
            ),
          ],
        ),
      ),
    ),
  );
}

class BrowsePosition {
  int row = 0;
  final columns = <int, int>{};
  double verticalOffset = 0;
  final horizontalOffsets = <int, double>{};
  bool menuOpen = false;
  VoidCallback? closeMenu;

  int get column => columns[row] ?? 0;
}

class RowPolicy {
  const RowPolicy(this.position, this.shelves);
  final BrowsePosition position;
  final List<Shelf> shelves;

  void move(AxisDirection arrow) {
    final row = position.row;
    final column = position.column;
    switch (arrow) {
      case AxisDirection.left:
        if (column == 0) {
          position.menuOpen = true;
        } else {
          position.columns[row] = column - 1;
        }
      case AxisDirection.right:
        position.columns[row] = (column + 1).clamp(
          0,
          shelves[row].items.length - 1,
        );
      case AxisDirection.up:
        position.row = (row - 1).clamp(0, shelves.length - 1);
      case AxisDirection.down:
        position.row = (row + 1).clamp(0, shelves.length - 1);
    }
  }
}

class HomeScreen extends StatefulWidget {
  const HomeScreen({
    super.key,
    required this.shelves,
    required this.position,
    required this.cold,
    required this.returned,
    required this.onReady,
    required this.open,
  });

  final List<Shelf> shelves;
  final BrowsePosition position;
  final bool cold, returned;
  final VoidCallback onReady, open;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  late final ScrollController vertical;
  late MediaItem hero;
  late bool cold;
  Timer? dwell;
  int heroRequest = 0;
  final decoded = <int>{};
  int visiblePosters = 0;
  int menuItem = 0;
  String? paintedFocus;
  bool announcedBack = false;

  BrowsePosition get pos => widget.position;
  MediaItem get current => widget.shelves[pos.row].items[pos.column];

  @override
  void initState() {
    super.initState();
    cold = widget.cold;
    hero = current;
    pos.closeMenu = closeMenu;
    vertical = ScrollController(initialScrollOffset: pos.verticalOffset)
      ..addListener(() => pos.verticalOffset = vertical.offset);
  }

  @override
  void dispose() {
    dwell?.cancel();
    pos.closeMenu = null;
    vertical.dispose();
    super.dispose();
  }

  void closeMenu() => setState(() => pos.menuOpen = false);

  void changeHero(MediaItem item) {
    dwell?.cancel();
    final request = ++heroRequest;
    dwell = Timer(const Duration(milliseconds: 250), () async {
      final viewport = MediaQuery.sizeOf(context);
      final size = coverSize(
        BoxConstraints.tight(Size(viewport.width, _heroHeight)),
        16 / 9,
      );
      await precacheImage(
        Artwork.provider(
          item.backdrop,
          size,
          MediaQuery.devicePixelRatioOf(context),
        ),
        context,
      );
      if (mounted && heroRequest == request) {
        setState(() => hero = item);
      }
    });
  }

  KeyEventResult handleKey(FocusNode node, KeyEvent event) {
    if (!isPress(event)) return KeyEventResult.ignored;
    final arrow = direction(event.logicalKey);
    final select = isSelect(event.logicalKey);
    if (arrow == null && !select) return KeyEventResult.ignored;
    if (cold) return KeyEventResult.handled;
    if (pos.menuOpen) {
      if (arrow == AxisDirection.right || (select && event is KeyDownEvent)) {
        closeMenu();
      } else if (arrow == AxisDirection.up || arrow == AxisDirection.down) {
        setState(() {
          menuItem = (menuItem + (arrow == AxisDirection.up ? -1 : 1)).clamp(
            0,
            5,
          );
        });
      }
    } else if (arrow != null) {
      final row = pos.row;
      final id = current.id;
      setState(() => RowPolicy(pos, widget.shelves).move(arrow));
      if (pos.menuOpen) {
        paintedFocus = null;
      } else if (id != current.id) {
        changeHero(current);
      }
      if (pos.row != row && vertical.hasClients) {
        final target = pos.row == 0
            ? 0.0
            : _heroHeight + _rowHeight * pos.row - 48;
        vertical.jumpTo(target.clamp(0.0, vertical.position.maxScrollExtent));
      }
    } else if (event is KeyDownEvent) {
      widget.open();
    }
    return KeyEventResult.handled;
  }

  void focusPainted(String id) {
    if (!mounted || pos.menuOpen || current.id != id) return;
    if (paintedFocus != id) {
      paintedFocus = id;
      mark('FOCUS $id');
    }
    if (widget.returned && !announcedBack) {
      announcedBack = true;
      mark('BACK home $id');
    }
    maybeReady();
  }

  void posterPainted(int column) {
    if (!mounted || !cold) return;
    decoded.add(column);
    maybeReady();
  }

  void maybeReady() {
    if (cold &&
        paintedFocus == widget.shelves.first.items.first.id &&
        visiblePosters > 0 &&
        Iterable<int>.generate(visiblePosters).every(decoded.contains)) {
      cold = false;
      widget.onReady();
      mark('READY home');
    }
  }

  @override
  Widget build(BuildContext context) => TvFocus(
    onKey: handleKey,
    child: Material(
      color: canvas,
      child: LayoutBuilder(
        builder: (context, box) {
          visiblePosters = ((box.maxWidth - _contentStart) / _posterStride)
              .ceil()
              .clamp(1, widget.shelves.first.items.length);
          return Stack(
            alignment: Alignment.topLeft,
            children: [
              Positioned(
                right: 0,
                top: 0,
                width: box.maxWidth * 5 / 6,
                height: box.maxHeight * 760 / 1080,
                child: AnimatedSwitcher(
                  duration: const Duration(milliseconds: 250),
                  layoutBuilder: (current, previous) => Stack(
                    fit: StackFit.expand,
                    children: [...previous, ?current],
                  ),
                  child: BackdropArt(key: ValueKey(hero.backdrop), item: hero),
                ),
              ),
              Positioned(
                left: 0,
                top: 0,
                width: box.maxWidth * 5 / 6,
                height: box.maxHeight * 760 / 1080,
                child: const DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      colors: [
                        canvas,
                        Color(0xEB0A0A0F),
                        Color(0x990A0A0F),
                        Color(0x000A0A0F),
                      ],
                      stops: [0, 760 / 1600, 1180 / 1600, 1],
                    ),
                  ),
                ),
              ),
              Positioned(
                left: 0,
                right: 0,
                top: 0,
                height: box.maxHeight * 760 / 1080,
                child: const DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [Color(0x000A0A0F), Color(0x000A0A0F), canvas],
                      stops: [0, .5, 1],
                    ),
                  ),
                ),
              ),
              CustomScrollView(
                controller: vertical,
                scrollCacheExtent: const ScrollCacheExtent.viewport(1),
                physics: const NeverScrollableScrollPhysics(),
                slivers: [
                  SliverToBoxAdapter(child: HeroPanel(item: hero)),
                  SliverPadding(
                    padding: const EdgeInsets.only(left: _railWidth),
                    sliver: SliverFixedExtentList(
                      itemExtent: _rowHeight,
                      delegate: SliverChildBuilderDelegate(
                        (context, index) => RepaintBoundary(
                          key: ValueKey(widget.shelves[index].id),
                          child: PosterRow(
                            shelf: widget.shelves[index],
                            activeColumn: pos.columns[index] ?? 0,
                            active: !pos.menuOpen && index == pos.row,
                            initialOffset: pos.horizontalOffsets[index] ?? 0,
                            onScroll: (value) =>
                                pos.horizontalOffsets[index] = value,
                            onFocusPaint: focusPainted,
                            onFirstDecode: cold && index == 0
                                ? posterPainted
                                : null,
                          ),
                        ),
                        childCount: widget.shelves.length,
                        addAutomaticKeepAlives: false,
                        addRepaintBoundaries: false,
                      ),
                    ),
                  ),
                ],
              ),
              const Positioned(
                left: 0,
                top: 0,
                bottom: 0,
                width: 130,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      colors: [
                        Color(0xD90A0A0F),
                        Color(0x8C0A0A0F),
                        Color(0x000A0A0F),
                      ],
                      stops: [0, 110 / 260, 1],
                    ),
                  ),
                ),
              ),
              if (pos.menuOpen)
                const Positioned.fill(
                  child: GradientBox(
                    colors: [canvas, Color(0xCC0A0A0F), Color(0x660A0A0F)],
                  ),
                ),
              Positioned(
                top: 0,
                bottom: 0,
                left: 0,
                child: Rail(expanded: pos.menuOpen, selected: menuItem),
              ),
            ],
          );
        },
      ),
    ),
  );
}

class HeroPanel extends StatelessWidget {
  const HeroPanel({super.key, required this.item});
  final MediaItem item;

  @override
  Widget build(BuildContext context) => RepaintBoundary(
    child: SizedBox(
      height: _heroHeight,
      child: Stack(
        fit: StackFit.expand,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(_contentStart, 56, 32, 0),
            child: Align(
              alignment: Alignment.topLeft,
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 520),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      item.title,
                      style: titleStyle,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    const SizedBox(height: 12),
                    Text(item.meta, style: metaStyle),
                    const SizedBox(height: 12),
                    Text(
                      item.overview,
                      style: bodyStyle,
                      maxLines: 3,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    ),
  );
}

class PosterRow extends StatefulWidget {
  const PosterRow({
    super.key,
    required this.shelf,
    required this.activeColumn,
    required this.active,
    required this.initialOffset,
    required this.onScroll,
    required this.onFocusPaint,
    this.onFirstDecode,
  });

  final Shelf shelf;
  final int activeColumn;
  final bool active;
  final double initialOffset;
  final ValueChanged<double> onScroll;
  final ValueChanged<String> onFocusPaint;
  final ValueChanged<int>? onFirstDecode;

  @override
  State<PosterRow> createState() => _PosterRowState();
}

class _PosterRowState extends State<PosterRow> {
  late final ScrollController horizontal;

  @override
  void initState() {
    super.initState();
    horizontal = ScrollController(initialScrollOffset: widget.initialOffset)
      ..addListener(() => widget.onScroll(horizontal.offset));
  }

  @override
  void didUpdateWidget(PosterRow oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!widget.active ||
        widget.activeColumn == oldWidget.activeColumn ||
        !horizontal.hasClients)
      return;
    final start = _gutter + widget.activeColumn * _posterStride;
    final end = start + _posterWidth;
    final viewport = horizontal.position.viewportDimension;
    final candidate = horizontal.offset.clamp(end + 12 - viewport, start - 12);
    final target = candidate.clamp(0.0, horizontal.position.maxScrollExtent);
    if (target != horizontal.offset) {
      horizontal.jumpTo(target);
    }
  }

  @override
  void dispose() {
    horizontal.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      Padding(
        padding: const EdgeInsets.only(left: _gutter),
        child: Text(
          widget.shelf.title,
          style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w600),
        ),
      ),
      Expanded(
        child: LayoutBuilder(
          builder: (context, box) => ListView.builder(
            controller: horizontal,
            physics: const NeverScrollableScrollPhysics(),
            scrollCacheExtent: const ScrollCacheExtent.viewport(1),
            padding: const EdgeInsets.only(left: _gutter, right: 24),
            scrollDirection: Axis.horizontal,
            itemExtent: _posterStride,
            addAutomaticKeepAlives: false,
            itemCount: widget.shelf.items.length,
            itemBuilder: (context, index) {
              final item = widget.shelf.items[index];
              final focused = widget.active && widget.activeColumn == index;
              return PosterCard(
                key: ValueKey(item.id),
                item: item,
                focused: focused,
                onFocusPaint: widget.onFocusPaint,
                onDecoded: widget.onFirstDecode == null
                    ? null
                    : () => widget.onFirstDecode?.call(index),
              );
            },
          ),
        ),
      ),
    ],
  );
}

class PosterCard extends StatelessWidget {
  const PosterCard({
    super.key,
    required this.item,
    required this.focused,
    required this.onFocusPaint,
    this.onDecoded,
  });

  final MediaItem item;
  final bool focused;
  final ValueChanged<String> onFocusPaint;
  final VoidCallback? onDecoded;

  @override
  Widget build(BuildContext context) {
    const radius = BorderRadius.all(Radius.circular(8));
    if (focused) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (context.mounted) onFocusPaint(item.id);
      });
    }
    return Align(
      alignment: Alignment.centerLeft,
      child: AnimatedScale(
        scale: focused ? 1.1 : 1,
        duration: const Duration(milliseconds: 150),
        child: Semantics(
          label: item.title,
          button: true,
          focusable: true,
          focused: focused,
          child: Container(
            width: _posterWidth,
            height: _posterHeight,
            decoration: BoxDecoration(
              borderRadius: radius,
              boxShadow: focused
                  ? const [
                      BoxShadow(
                        color: Color(0x99000000),
                        offset: Offset(0, 8),
                        blurRadius: 24,
                      ),
                    ]
                  : null,
            ),
            foregroundDecoration: focused
                ? BoxDecoration(
                    borderRadius: radius,
                    border: Border.all(color: Colors.white, width: 3),
                  )
                : null,
            child: ClipRRect(
              borderRadius: radius,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  Artwork(
                    url: item.poster,
                    size: const Size(_posterWidth, _posterHeight),
                    painted: onDecoded,
                  ),
                  const DecoratedBox(
                    decoration: BoxDecoration(
                      gradient: LinearGradient(
                        begin: Alignment.topCenter,
                        end: Alignment.bottomCenter,
                        colors: [Color(0x000A0A0F), Color(0xE60A0A0F)],
                      ),
                    ),
                  ),
                  Positioned(
                    left: 8,
                    right: 8,
                    bottom: 8,
                    child: Text(
                      item.title,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(
                        color: Colors.white,
                        fontSize: 13,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class Rail extends StatelessWidget {
  const Rail({super.key, required this.expanded, required this.selected});
  final bool expanded;
  final int selected;

  static const entries = [
    ('rail-home', 'Главная'),
    ('rail-catalog', 'Каталог'),
    ('rail-search', 'Поиск'),
    ('rail-favorites', 'Избранное'),
    ('rail-history', 'История'),
    ('rail-settings', 'Настройки'),
  ];

  @override
  Widget build(BuildContext context) => AnimatedContainer(
    duration: const Duration(milliseconds: 200),
    width: expanded ? 260 : _railWidth,
    clipBehavior: Clip.hardEdge,
    decoration: const BoxDecoration(color: Colors.transparent),
    child: Padding(
      padding: const EdgeInsets.fromLTRB(20, 30, 20, 0),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            expanded ? 'plasma' : 'P',
            style: titleStyle.copyWith(color: accent, fontSize: 26),
          ),
          const SizedBox(height: 24),
          for (final (index, (icon, label)) in entries.indexed)
            Semantics(
              label: label,
              focused: expanded && index == selected,
              excludeSemantics: true,
              child: Container(
                height: 40,
                padding: const EdgeInsets.only(left: 10),
                decoration: BoxDecoration(
                  color: expanded && index == selected
                      ? Colors.white
                      : Colors.transparent,
                  borderRadius: BorderRadius.circular(20),
                ),
                child: Row(
                  children: [
                    ProtoIcon(
                      icon,
                      color: expanded && index == selected
                          ? canvas
                          : index == 0
                          ? accent
                          : muted,
                    ),
                    if (expanded) ...[
                      const SizedBox(width: 12),
                      Flexible(
                        child: Text(
                          label,
                          overflow: TextOverflow.clip,
                          maxLines: 1,
                          style: TextStyle(
                            color: index == selected ? canvas : ink,
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
        ],
      ),
    ),
  );
}
