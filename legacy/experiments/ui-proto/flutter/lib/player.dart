import 'dart:async';

// Keep the SDK-bundled Material widgets for this pinned Flutter experiment.
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'shared.dart';

class PlayerScreen extends StatefulWidget {
  const PlayerScreen({super.key, required this.item, required this.video});
  final MediaItem item;
  final Uri video;

  @override
  State<PlayerScreen> createState() => _PlayerScreenState();
}

class _PlayerScreenState extends State<PlayerScreen> {
  bool overlay = true;
  bool playing = true;
  bool tracks = false;
  bool ready = false;
  bool failed = false;
  bool readingTime = false;
  int selected = 1;
  int position = 0;
  int duration = 0;
  Timer? hideTimer;
  Timer? clock;

  @override
  void initState() {
    super.initState();
    channel.setMethodCallHandler(onHostEvent);
    unawaited(start());
    wake();
    clock = Timer.periodic(const Duration(milliseconds: 250), (_) {
      if (overlay) unawaited(readTime());
    });
  }

  @override
  void dispose() {
    hideTimer?.cancel();
    clock?.cancel();
    channel.setMethodCallHandler(null);
    unawaited(channel.invokeMethod<void>('stop'));
    super.dispose();
  }

  Future<void> start() async {
    try {
      await channel.invokeMethod<void>('play', widget.video.toString());
    } on PlatformException {
      if (mounted) setState(() => failed = true);
    }
  }

  Future<void> onHostEvent(MethodCall call) async {
    if (!mounted) return;
    if (call.method == 'firstFrame' && !ready) {
      setState(() => ready = true);
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) mark('READY player');
      });
    } else if (call.method == 'playbackState') {
      setState(() => playing = call.arguments as bool);
    } else if (call.method == 'playbackError') {
      setState(() => failed = true);
    }
  }

  Future<void> readTime() async {
    if (readingTime) return;
    readingTime = true;
    try {
      final elapsed = await channel.invokeMethod<int>('position') ?? 0;
      if (!mounted || !overlay) return;
      final length = await channel.invokeMethod<int>('duration') ?? 0;
      if (mounted && (elapsed != position || length != duration)) {
        setState(() {
          position = elapsed;
          duration = length;
        });
      }
    } finally {
      readingTime = false;
    }
  }

  void wake() {
    hideTimer?.cancel();
    hideTimer = Timer(const Duration(seconds: 4), () {
      setState(() {
        overlay = false;
        tracks = false;
      });
    });
  }

  void seek(int seconds) => unawaited(
    channel.invokeMethod<void>('seekBy', seconds * 1000).then((_) {
      if (mounted) return readTime();
    }),
  );

  void togglePlayback() {
    if (playing) {
      unawaited(channel.invokeMethod<void>('pause'));
    } else {
      unawaited(start());
    }
  }

  KeyEventResult handleKey(FocusNode node, KeyEvent event) {
    if (!isPress(event)) return KeyEventResult.ignored;
    final arrow = direction(event.logicalKey);
    final select = isSelect(event.logicalKey);
    if (arrow == null && !select) return KeyEventResult.ignored;
    final wasVisible = overlay;
    setState(() => overlay = true);
    wake();
    if (!wasVisible) unawaited(readTime());
    if (!wasVisible && !select) return KeyEventResult.handled;
    switch (arrow) {
      case AxisDirection.up:
        setState(() => selected = 0);
      case AxisDirection.down:
        if (selected == 0) setState(() => selected = 1);
      case AxisDirection.left:
      case AxisDirection.right:
        final step = arrow == AxisDirection.left ? -1 : 1;
        if (selected == 0) {
          seek(10 * step);
        } else {
          setState(() => selected = (selected + step).clamp(1, 4));
        }
      case null:
        if (event is! KeyDownEvent) break;
        switch (wasVisible ? selected : 1) {
          case 0:
          case 1:
            togglePlayback();
          case 2:
            seek(-10);
          case 3:
            seek(10);
          case 4:
            setState(() => tracks = !tracks);
        }
    }
    return KeyEventResult.handled;
  }

  String time(int milliseconds) {
    final seconds = milliseconds ~/ 1000;
    return '${seconds ~/ 60}:${(seconds % 60).toString().padLeft(2, '0')}';
  }

  @override
  Widget build(BuildContext context) => TvFocus(
    onKey: handleKey,
    child: Material(
      type: MaterialType.transparency,
      child: Stack(
        fit: StackFit.expand,
        children: [
          if (failed) const Center(child: Text('Ошибка воспроизведения')),
          if (overlay) ...[
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              height: 130,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  const GradientBox(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [Color(0xCC0A0A0F), Color(0x000A0A0F)],
                  ),
                  Padding(
                    padding: const EdgeInsets.fromLTRB(48, 32, 48, 0),
                    child: Text(
                      widget.item.title,
                      style: titleStyle.copyWith(fontSize: 24),
                      maxLines: 2,
                    ),
                  ),
                ],
              ),
            ),
            Positioned(
              bottom: 0,
              left: 0,
              right: 0,
              height: 170,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  const GradientBox(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [
                      Color(0x000A0A0F),
                      Color(0xB30A0A0F),
                      Color(0xE60A0A0F),
                    ],
                    stops: [0, .6, 1],
                  ),
                  Padding(
                    padding: const EdgeInsets.fromLTRB(48, 18, 48, 28),
                    child: Column(
                      mainAxisAlignment: MainAxisAlignment.end,
                      children: [
                        Semantics(
                          label: 'Позиция воспроизведения',
                          focusable: true,
                          focused: selected == 0,
                          child: DecoratedBox(
                            decoration: BoxDecoration(
                              border: Border.all(
                                color: selected == 0
                                    ? Colors.white
                                    : Colors.transparent,
                                width: 2,
                              ),
                              borderRadius: BorderRadius.circular(6),
                            ),
                            child: Padding(
                              padding: const EdgeInsets.all(3),
                              child: LinearProgressIndicator(
                                minHeight: 4,
                                value: duration > 0
                                    ? (position / duration).clamp(0.0, 1.0)
                                    : 0,
                                backgroundColor: Colors.white38,
                                color: accent,
                              ),
                            ),
                          ),
                        ),
                        const SizedBox(height: 6),
                        Row(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            Text(time(position)),
                            Text(time(duration)),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Row(
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            TvPill(
                              label: playing ? 'Пауза' : 'Воспроизвести',
                              icon: playing ? 'player-pause' : 'player-play',
                              selected: selected == 1,
                            ),
                            const SizedBox(width: 12),
                            TvPill(
                              label: 'Назад на 10 секунд',
                              icon: 'player-rewind10',
                              selected: selected == 2,
                            ),
                            const SizedBox(width: 12),
                            TvPill(
                              label: 'Вперёд на 10 секунд',
                              icon: 'player-forward10',
                              selected: selected == 3,
                            ),
                            const SizedBox(width: 12),
                            TvPill(
                              label: 'Дорожки',
                              icon: 'player-tracks',
                              selected: selected == 4,
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
            if (tracks)
              Positioned(
                right: 48,
                bottom: 150,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: surface,
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: const Padding(
                    padding: EdgeInsets.all(20),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          'Дорожки',
                          style: TextStyle(fontWeight: FontWeight.w600),
                        ),
                        SizedBox(height: 12),
                        Text('Русская · Стерео'),
                        SizedBox(height: 8),
                        Text('Оригинал · Стерео'),
                      ],
                    ),
                  ),
                ),
              ),
          ],
        ],
      ),
    ),
  );
}
