#!/usr/bin/env python3
"""Юнит-тесты разборов measure.py на записанных выводах (CONTRACT §5).

Запуск: `python3 -m unittest discover -s measure` или `python3 measure/test_parse.py`.
Образцы — реальные выводы adb-команд (записаны с эмулятора/устройства при смоук-прогоне).
"""

import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from measure import (
    parse_am_start_w,
    parse_app_pids,
    parse_framestats,
    parse_logcat_markers,
    parse_meminfo_pss,
    parse_sf_latency,
    parse_surface_layers,
)

AM_START_W_SAMPLE = """Status: ok
LaunchState: COLD
Activity: app.plasmatv.proto.web/app.plasmatv.proto.web.MainActivity
ThisTime: 1234
TotalTime: 1456
WaitTime: 1502
Complete
"""

MEMINFO_SAMPLE = """Applications Memory Usage (in Kilobytes):
Uptime: 123456 Realtime: 234567

** MEMINFO in pid 12345 [app.plasmatv.proto.web] **
                   Pss  Private  Private  SwapPss     Heap     Heap     Heap
                 Total    Dirty    Clean    Dirty     Size    Alloc     Free
                ------   ------   ------   ------   ------   ------   ------
  Native Heap     8123     8000      123      200    12000    10000     2000
  Dalvik Heap    15234    15000      234      100    20000    17000     3000
       TOTAL    45678    40000     5678      300    40000    30000    10000
"""

PS_SAMPLE = """USER           PID  PPID  VSZ    RSS  WCHAN              ADDR S  NAME
u0_a123        12345   1   1234567 12345  0                0 S  app.plasmatv.proto.web
u0_a123        12346   12345 234567 23456 0                0 S  app.plasmatv.proto.web:sandboxed_process0
u0_a999        12347   1   345678 34567 0                0 S  com.android.settings
"""

LOGCAT_SAMPLE = """1766095215.123 I UIPROTO: READY home
1766095216.456 I UIPROTO: FOCUS r0i5
1766095220.789 I UIPROTO: READY details r0i5
1766095221.012 I UIPROTO: READY player
1766095230.345 I UIPROTO: BACK home r0i5
1766095240.001 I UIPROTO: KEY_RIGHT
1766095240.123 I UIPROTO: FOCUS r0i6
"""


class ParseTests(unittest.TestCase):
    def test_am_start_w_total_time(self):
        self.assertEqual(parse_am_start_w(AM_START_W_SAMPLE), 1456)

    def test_am_start_w_missing(self):
        self.assertIsNone(parse_am_start_w("Status: ok\nComplete\n"))

    def test_meminfo_pss_total_row(self):
        self.assertEqual(parse_meminfo_pss(MEMINFO_SAMPLE), 45678)

    def test_meminfo_no_total_row(self):
        self.assertIsNone(parse_meminfo_pss("no data here\n"))

    def test_app_pids_by_name(self):
        pids = parse_app_pids(PS_SAMPLE, "app.plasmatv.proto.web")
        self.assertEqual(pids, [12345, 12346])

    def test_logcat_markers(self):
        markers = parse_logcat_markers(LOGCAT_SAMPLE)
        kinds = [(m["marker"], m.get("itemId")) for m in markers]
        self.assertIn(("READY home", None), kinds)
        self.assertIn(("FOCUS r0i5", "r0i5"), kinds)
        self.assertIn(("FOCUS r0i6", "r0i6"), kinds)
        self.assertIn(("READY details r0i5", "r0i5"), kinds)
        self.assertIn(("READY player", None), kinds)
        self.assertIn(("BACK home r0i5", "r0i5"), kinds)
        self.assertIn(("KEY_RIGHT", "RIGHT"), kinds)

    def test_logcat_marker_order(self):
        markers = parse_logcat_markers(LOGCAT_SAMPLE)
        epochs = [m["epochMs"] for m in markers]
        self.assertEqual(epochs, sorted(epochs))

    def test_framestats_empty(self):
        stats = parse_framestats("Stats since: 811878634189ns\n")
        self.assertIsNone(stats["frames"])
        self.assertIsNone(stats["p50Ms"])

    def test_framestats_zero_frames_no_placeholder(self):
        # При 0 кадров gfxinfo выдаёт заглушку 4950 мс — парсер не должен её сообщать.
        sample = "Total frames rendered: 0\nJanky frames: 0 (0.00%)\n50th percentile: 4950ms\n95th percentile: 4950ms\n"
        stats = parse_framestats(sample)
        self.assertEqual(stats["frames"], 0)
        self.assertEqual(stats["jank"], 0)
        self.assertIsNone(stats["p50Ms"])
        self.assertIsNone(stats["p95Ms"])

    def test_framestats_summary(self):
        # Реальный вывод `dumpsys gfxinfo <pkg> framestats` на tv34 (Android 14):
        # сводка по окну, включая «…th gpu percentile», который не должен сопоставляться.
        sample = (
            "Stats since: 811878634189ns\n"
            "Total frames rendered: 39\n"
            "Janky frames: 9 (23.08%)\n"
            "50th percentile: 16ms\n"
            "90th percentile: 81ms\n"
            "95th percentile: 200ms\n"
            "99th percentile: 500ms\n"
            "50th gpu percentile: 4ms\n"
            "95th gpu percentile: 4950ms\n"
        )
        stats = parse_framestats(sample)
        self.assertEqual(stats["frames"], 39)
        self.assertEqual(stats["jank"], 9)
        self.assertEqual(stats["p50Ms"], 16)
        self.assertEqual(stats["p95Ms"], 200)
        self.assertEqual(stats["p99Ms"], 500)

    def test_surface_layers_matching_package(self):
        sample = (
            "Layer name: SurfaceView[app.plasmatv.proto.web]\n"
            "Layer name: app.plasmatv.proto.web/app.plasmatv.proto.web.MainActivity\n"
            "Layer name: com.android.systemui/statusbar\n"
        )
        layers = parse_surface_layers(sample, "app.plasmatv.proto.web")
        self.assertEqual(len(layers), 2)
        self.assertTrue(all("app.plasmatv.proto.web" in layer for layer in layers))

    def test_sf_latency_intervals(self):
        # Строки «desired actual frame», наноактивности; actual == 0 — кадра не было.
        sample = (
            "1000000000 1000000000 1\n"
            "1016000000 1016500000 1\n"
            "1033000000 0 0\n"
            "1050000000 1050200000 1\n"
        )
        stats = parse_sf_latency(sample)
        self.assertEqual(stats["frames"], 3)
        # Интервалы: 16.5 мс и 33.7 мс; p50 — первый, p95 — второй.
        self.assertEqual(stats["p50Ms"], 16.5)
        self.assertEqual(stats["p95Ms"], 33.7)

    def test_surface_layers_android_36_requested_state(self):
        sample = (
            "RequestedLayerState{SurfaceView[app.plasmatv.proto.flutter.skia/"
            "app.plasmatv.proto.flutter.MainActivity]#99 parentId=98 z=1}\n"
            "RequestedLayerState{com.android.systemui/statusbar#42 parentId=5}\n"
        )
        self.assertEqual(
            parse_surface_layers(sample, "app.plasmatv.proto.flutter.skia"),
            ["SurfaceView[app.plasmatv.proto.flutter.skia/"
             "app.plasmatv.proto.flutter.MainActivity]#99"],
        )

    def test_sf_latency_no_frames(self):
        stats = parse_sf_latency("1000000000 0 0\n1016000000 0 0\n")
        self.assertEqual(stats["frames"], 0)
        self.assertIsNone(stats["p50Ms"])

    def test_sf_latency_single_frame_no_percentiles(self):
        stats = parse_sf_latency("1000000000 1000000000 1\n")
        self.assertEqual(stats["frames"], 1)
        self.assertIsNone(stats["p50Ms"])


if __name__ == "__main__":
    unittest.main()
