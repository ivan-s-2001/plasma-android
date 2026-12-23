import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
// Keep the SDK-bundled Material widgets for this pinned Flutter experiment.
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'home.dart';
import 'player.dart';
import 'shared.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  PaintingBinding.instance.imageCache
    ..maximumSize = 96
    ..maximumSizeBytes = 48 << 20;
  LicenseRegistry.addLicense(() async* {
    yield LicenseEntryWithLineBreaks([
      'Inter',
    ], await rootBundle.loadString('fonts/LICENSE.txt'));
  });
  final catalog = loadCatalog();
  runApp(
    MaterialApp(
      debugShowCheckedModeBanner: false,
      theme: ThemeData.dark().copyWith(
        textTheme: ThemeData.dark().textTheme.apply(
          fontFamily: 'Inter',
          bodyColor: ink,
          displayColor: ink,
        ),
      ),
      home: FutureBuilder(
        future: catalog,
        builder: (context, snapshot) {
          if (snapshot.hasError) {
            return const Material(
              color: canvas,
              child: Center(child: Text('Не удалось загрузить каталог')),
            );
          }
          final data = snapshot.data;
          if (data == null) return const HomeSkeleton();
          return Prototype(rows: data.rows, video: data.video);
        },
      ),
    ),
  );
}

Future<({List<Shelf> rows, Uri video})> loadCatalog() async {
  final launchUrl = await channel.invokeMethod<String>('baseUrl');
  final url = Uri.tryParse(launchUrl ?? '');
  if (url == null ||
      !(url.isScheme('http') || url.isScheme('https')) ||
      url.host.isEmpty ||
      url.userInfo.isNotEmpty) {
    throw const FormatException('Launch requires an HTTP(S) baseUrl');
  }
  final base = url.path.endsWith('/') ? url : url.replace(path: '${url.path}/');
  final client = HttpClient()..connectionTimeout = const Duration(seconds: 10);
  try {
    final request = await client.getUrl(base.resolve('data.json'));
    final response = await request.close().timeout(const Duration(seconds: 10));
    if (response.statusCode != HttpStatus.ok) {
      throw HttpException('Catalog HTTP ${response.statusCode}');
    }
    final source = await utf8.decoder
        .bind(response)
        .join()
        .timeout(const Duration(seconds: 10));
    final rows = await compute(parseCatalog, (source, base));
    return (rows: rows, video: base.resolve('video.mp4'));
  } finally {
    client.close(force: true);
  }
}

List<Shelf> parseCatalog((String, Uri) input) {
  final (source, base) = input;
  final data = jsonDecode(source) as Map<String, dynamic>;
  final rows = (data['rows'] as List<dynamic>)
      .map((row) => Shelf.fromJson(row as Map<String, dynamic>, base))
      .toList();
  if (rows.isEmpty || rows.any((row) => row.items.isEmpty)) {
    throw const FormatException('Empty catalog');
  }
  return rows;
}

class Prototype extends StatefulWidget {
  const Prototype({super.key, required this.rows, required this.video});

  final List<Shelf> rows;
  final Uri video;

  @override
  State<Prototype> createState() => _PrototypeState();
}

enum Screen { home, details, player }

class _PrototypeState extends State<Prototype> {
  final browse = BrowsePosition();
  final favorites = <String>{};
  Screen screen = Screen.home;
  bool homeReady = false;
  bool returnedHome = false;

  MediaItem get item => widget.rows[browse.row].items[browse.column];

  void back() {
    if (screen == Screen.player) {
      setState(() => screen = Screen.details);
    } else if (screen == Screen.details) {
      setState(() {
        returnedHome = true;
        screen = Screen.home;
      });
    }
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: false,
    onPopInvokedWithResult: (didPop, _) {
      if (!didPop) {
        if (screen == Screen.home && browse.menuOpen) {
          browse.closeMenu?.call();
        } else {
          back();
        }
      }
    },
    child: switch (screen) {
      Screen.home => HomeScreen(
        shelves: widget.rows,
        position: browse,
        cold: !homeReady,
        returned: returnedHome,
        onReady: () => homeReady = true,
        open: () => setState(() => screen = Screen.details),
      ),
      Screen.details => DetailsScreen(
        item: item,
        favorite: favorites.contains(item.id),
        play: () => setState(() => screen = Screen.player),
        toggleFavorite: () => setState(() {
          if (!favorites.remove(item.id)) {
            favorites.add(item.id);
          }
        }),
      ),
      Screen.player => PlayerScreen(item: item, video: widget.video),
    },
  );
}

class DetailsScreen extends StatefulWidget {
  const DetailsScreen({
    super.key,
    required this.item,
    required this.favorite,
    required this.play,
    required this.toggleFavorite,
  });

  final MediaItem item;
  final bool favorite;
  final VoidCallback play;
  final VoidCallback toggleFavorite;

  @override
  State<DetailsScreen> createState() => _DetailsScreenState();
}

class _DetailsScreenState extends State<DetailsScreen> {
  final overviewScroll = ScrollController();
  int action = 0;
  bool ready = false;

  @override
  void dispose() {
    overviewScroll.dispose();
    super.dispose();
  }

  KeyEventResult key(FocusNode node, KeyEvent event) {
    if (!isPress(event)) return KeyEventResult.ignored;
    final arrow = direction(event.logicalKey);
    if (arrow == AxisDirection.left || arrow == AxisDirection.right) {
      setState(() {
        action = (action + (arrow == AxisDirection.left ? -1 : 1)).clamp(0, 2);
      });
    } else if (arrow == AxisDirection.up || arrow == AxisDirection.down) {
      final step = arrow == AxisDirection.up ? -112.0 : 112.0;
      final target = (overviewScroll.offset + step).clamp(
        0.0,
        overviewScroll.position.maxScrollExtent,
      );
      overviewScroll.jumpTo(target);
    } else if (isSelect(event.logicalKey)) {
      if (event is KeyDownEvent) {
        if (action == 0 || action == 1) {
          widget.play();
        } else {
          widget.toggleFavorite();
        }
      }
    } else {
      return KeyEventResult.ignored;
    }
    return KeyEventResult.handled;
  }

  @override
  Widget build(BuildContext context) => TvFocus(
    onKey: key,
    child: Material(
      color: canvas,
      child: Stack(
        fit: StackFit.expand,
        children: [
          RepaintBoundary(
            child: BackdropArt(
              item: widget.item,
              decoded: () {
                if (!mounted || ready) return;
                ready = true;
                mark('READY details ${widget.item.id}');
              },
            ),
          ),
          const GradientBox(
            colors: [
              canvas,
              Color(0xEB0A0A0F),
              Color(0x990A0A0F),
              Color(0x000A0A0F),
              Color(0x000A0A0F),
            ],
            stops: [0, 760 / 1920, 1180 / 1920, 1600 / 1920, 1],
          ),
          const GradientBox(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [Color(0x000A0A0F), Color(0x000A0A0F), canvas],
            stops: [0, 560 / 1080, 1],
          ),
          const Positioned(
            left: 0,
            top: 0,
            bottom: 0,
            width: 130,
            child: GradientBox(
              colors: [Color(0xD90A0A0F), Color(0x8C0A0A0F), Color(0x000A0A0F)],
              stops: [0, 110 / 260, 1],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(112, 60, 48, 24),
            child: Align(
              alignment: Alignment.topLeft,
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 520),
                child: SingleChildScrollView(
                  controller: overviewScroll,
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        widget.item.title,
                        style: titleStyle.copyWith(fontSize: 40),
                      ),
                      const SizedBox(height: 8),
                      Text(widget.item.meta, style: metaStyle),
                      const SizedBox(height: 20),
                      Wrap(
                        spacing: 12,
                        runSpacing: 12,
                        children: [
                          TvPill(label: 'Смотреть', selected: action == 0),
                          TvPill(label: 'Трейлер', selected: action == 1),
                          TvPill(
                            label: widget.favorite
                                ? 'В избранном'
                                : 'В избранное',
                            selected: action == 2,
                          ),
                        ],
                      ),
                      const SizedBox(height: 24),
                      Text(widget.item.overview, style: bodyStyle),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    ),
  );
}
