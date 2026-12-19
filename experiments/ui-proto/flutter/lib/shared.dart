import 'dart:async';

import 'package:cached_network_image/cached_network_image.dart';
// Keep the SDK-bundled Material widgets for this pinned Flutter experiment.
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_svg/flutter_svg.dart';

const channel = MethodChannel('app.plasmatv.proto.flutter/host');
const canvas = Color(0xFF0A0A0F);
const ink = Color(0xFFF4F3F8);
const muted = Color(0xFFB9B7C6);
const surface = Color(0xFF24242F);
const accent = Color(0xFFC7B6F7);
const titleStyle = TextStyle(
  fontSize: 34,
  height: 1.17,
  fontWeight: FontWeight.w700,
);
const metaStyle = TextStyle(fontSize: 13, color: muted);
const bodyStyle = TextStyle(fontSize: 15, height: 1.47, color: muted);

void mark(String message) =>
    unawaited(channel.invokeMethod<void>('mark', message));

bool isPress(KeyEvent event) =>
    event is KeyDownEvent || event is KeyRepeatEvent;

bool isSelect(LogicalKeyboardKey key) =>
    key == LogicalKeyboardKey.select ||
    key == LogicalKeyboardKey.enter ||
    key == LogicalKeyboardKey.numpadEnter ||
    key == LogicalKeyboardKey.gameButtonA ||
    key == LogicalKeyboardKey.space;

AxisDirection? direction(LogicalKeyboardKey key) {
  if (key == LogicalKeyboardKey.arrowLeft) return AxisDirection.left;
  if (key == LogicalKeyboardKey.arrowRight) return AxisDirection.right;
  if (key == LogicalKeyboardKey.arrowUp) return AxisDirection.up;
  if (key == LogicalKeyboardKey.arrowDown) return AxisDirection.down;
  return null;
}

class MediaItem {
  MediaItem.fromJson(Map<String, dynamic> json, Uri base)
    : id = json['id'] as String,
      title = json['title'] as String,
      year = json['year'] as int,
      rating = json['rating'] as num,
      overview = json['overview'] as String,
      poster = base.resolve(json['poster'] as String).toString(),
      backdrop = base.resolve(json['backdrop'] as String).toString();

  final String id, title, overview, poster, backdrop;
  final int year;
  final num rating;

  String get meta => '$year   ·   ★ ${rating.toStringAsFixed(1)}';
}

class Shelf {
  Shelf.fromJson(Map<String, dynamic> json, Uri base)
    : id = json['id'] as String,
      title = json['title'] as String,
      items = (json['items'] as List<dynamic>)
          .map((item) => MediaItem.fromJson(item as Map<String, dynamic>, base))
          .toList();

  final String id, title;
  final List<MediaItem> items;
}

class TvFocus extends StatelessWidget {
  const TvFocus({super.key, required this.onKey, required this.child});
  final FocusOnKeyEventCallback onKey;
  final Widget child;

  @override
  Widget build(BuildContext context) => FocusTraversalGroup(
    child: Focus(autofocus: true, onKeyEvent: onKey, child: child),
  );
}

int physical(double logical, double dpr) =>
    (logical * dpr).round().clamp(1, 8192);

Size coverSize(BoxConstraints box, double ratio) {
  final width = box.maxWidth;
  final height = box.maxHeight;
  return width / height > ratio
      ? Size(width, width / ratio)
      : Size(height * ratio, height);
}

class Artwork extends StatelessWidget {
  const Artwork({
    super.key,
    required this.url,
    required this.size,
    this.painted,
  });

  final String url;
  final Size size;
  final VoidCallback? painted;

  static ImageProvider provider(String url, Size size, double dpr) =>
      ResizeImage.resizeIfNeeded(
        physical(size.width, dpr),
        physical(size.height, dpr),
        CachedNetworkImageProvider(url),
      );

  @override
  Widget build(BuildContext context) => Image(
    image: provider(url, size, MediaQuery.devicePixelRatioOf(context)),
    fit: BoxFit.cover,
    errorBuilder: (context, error, stack) => const ColoredBox(color: surface),
    frameBuilder: (context, child, frame, synchronous) {
      if (frame == null) return const Shimmer();
      return TweenAnimationBuilder<double>(
        tween: Tween(begin: 0, end: 1),
        duration: const Duration(milliseconds: 150),
        onEnd: painted == null
            ? null
            : () => WidgetsBinding.instance.addPostFrameCallback((_) {
                if (context.mounted) painted!();
              }),
        child: child,
        builder: (context, opacity, child) =>
            Opacity(opacity: opacity, child: child),
      );
    },
  );
}

class Shimmer extends StatefulWidget {
  const Shimmer({super.key, this.child});

  final Widget? child;

  @override
  State<Shimmer> createState() => _ShimmerState();
}

class _ShimmerState extends State<Shimmer> with SingleTickerProviderStateMixin {
  late final phase = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 1200),
  )..repeat();

  @override
  void dispose() {
    phase.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: phase,
    child: widget.child ?? const ColoredBox(color: surface),
    builder: (context, child) {
      final center = phase.value * 4 - 2;
      return ShaderMask(
        blendMode: BlendMode.srcIn,
        shaderCallback: (bounds) => LinearGradient(
          begin: Alignment(center - 0.7, 0),
          end: Alignment(center + 0.7, 0),
          colors: const [surface, Color(0xFF363642), surface],
        ).createShader(bounds),
        child: child,
      );
    },
  );
}

class BackdropArt extends StatelessWidget {
  const BackdropArt({super.key, required this.item, this.decoded});
  final MediaItem item;
  final VoidCallback? decoded;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, box) => Artwork(
      url: item.backdrop,
      size: coverSize(box, 16 / 9),
      painted: decoded,
    ),
  );
}

class ProtoIcon extends StatelessWidget {
  const ProtoIcon(this.name, {super.key, required this.color});

  final String name;
  final Color color;

  @override
  Widget build(BuildContext context) => SvgPicture.asset(
    'icons/$name.svg',
    width: 20,
    height: 20,
    colorFilter: ColorFilter.mode(color, BlendMode.srcIn),
  );
}

class GradientBox extends StatelessWidget {
  const GradientBox({
    super.key,
    required this.colors,
    this.begin = Alignment.centerLeft,
    this.end = Alignment.centerRight,
    this.stops,
  });
  final List<Color> colors;
  final Alignment begin, end;
  final List<double>? stops;

  @override
  Widget build(BuildContext context) => DecoratedBox(
    decoration: BoxDecoration(
      gradient: LinearGradient(
        begin: begin,
        end: end,
        colors: colors,
        stops: stops,
      ),
    ),
  );
}

class TvPill extends StatelessWidget {
  const TvPill({
    super.key,
    required this.label,
    required this.selected,
    this.icon,
  });
  final String label;
  final bool selected;
  final String? icon;

  @override
  Widget build(BuildContext context) => Semantics(
    button: true,
    focusable: true,
    focused: selected,
    label: label,
    excludeSemantics: true,
    child: Container(
      height: 44,
      padding: EdgeInsets.symmetric(horizontal: icon == null ? 16 : 12),
      decoration: BoxDecoration(
        color: selected ? Colors.white : surface,
        borderRadius: BorderRadius.circular(24),
        boxShadow: selected
            ? [
                BoxShadow(
                  color: icon == null
                      ? const Color(0x99000000)
                      : const Color(0x80000000),
                  offset: Offset(0, icon == null ? 8 : 6),
                  blurRadius: icon == null ? 24 : 16,
                ),
              ]
            : null,
      ),
      child: Center(
        widthFactor: 1,
        child: icon == null
            ? Text(
                label,
                style: TextStyle(
                  color: selected ? canvas : ink,
                  fontWeight: FontWeight.w600,
                ),
              )
            : ProtoIcon(icon!, color: selected ? canvas : ink),
      ),
    ),
  );
}
