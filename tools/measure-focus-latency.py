#!/usr/bin/env python3
"""Measure D-pad press -> presented frame latency from a Perfetto trace.

For every key press the script takes the key event time recorded by the input pipeline
(``deliverInputEvent ... eventTimeNano=`` in the app), the first ``Choreographer#doFrame``
of the app after the event was delivered, and the presentation time of that frame from
SurfaceFlinger FrameTimeline. Latency = presentation - key event time. Panel processing
inside the TV after presentation is not included; it does not depend on the app.

Requires Android 12+ (FrameTimeline) and the ``perfetto`` Python package
(``pip install perfetto``), which downloads ``trace_processor`` on first use.
"""
import argparse
import re
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

KEYS = {"vertical": (20, 19), "horizontal": (22, 21), "rail": (21, 22)}
DEVICE_TRACE = "/data/misc/perfetto-traces/plasma-focus-latency.pftrace"
EVENT_TIME = re.compile(r"eventTimeNano=(\d+)")
VSYNC = re.compile(r"Choreographer#doFrame (\d+)")
GROUP_GAP_NS = 200_000_000  # DOWN and UP of one `input keyevent` arrive within a few ms.

CONFIG = """
buffers {{ size_kb: 65536 fill_policy: RING_BUFFER }}
data_sources {{ config {{ name: "android.surfaceflinger.frametimeline" }} }}
data_sources {{ config {{ name: "linux.process_stats" process_stats_config {{ scan_all_processes_on_start: true }} }} }}
data_sources {{ config {{ name: "linux.ftrace" ftrace_config {{
  atrace_categories: "input" atrace_categories: "view" atrace_categories: "gfx"
  atrace_apps: "{package}"
}} }} }}
duration_ms: {duration_ms}
"""


def capture(args, adb):
    def shell(*command, **kw):
        return subprocess.check_output(adb + ["shell"] + list(command), text=True, timeout=120, **kw)

    activities = shell("dumpsys", "activity", "activities")
    if not any(args.package + "/" in line and "ResumedActivity" in line for line in activities.splitlines()):
        raise SystemExit("Open the selected package on the screen under test before measuring.")
    first, second = KEYS[args.scenario]
    duration_ms = int((args.pairs * 2 * args.pause + 3) * 1000)
    config = CONFIG.format(package=args.package, duration_ms=duration_ms)
    tracer = subprocess.Popen(adb + ["shell", "perfetto", "--txt", "-c", "-", "-o", DEVICE_TRACE],
                              stdin=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    tracer.stdin.write(config)
    tracer.stdin.close()
    started, log = threading.Event(), []

    def drain():  # perfetto prints "Connected to the Perfetto traced service" once tracing runs.
        for line in tracer.stderr:
            log.append(line)
            if "connected to the perfetto traced service" in line.lower():
                started.set()
    threading.Thread(target=drain, daemon=True).start()
    if not started.wait(15):
        tracer.kill()
        raise SystemExit("perfetto did not start:\n" + "".join(log))
    time.sleep(1)
    shell(f"for i in $(seq {args.pairs}); do input keyevent {first}; sleep {args.pause}; "
          f"input keyevent {second}; sleep {args.pause}; done")
    tracer.wait(timeout=duration_ms / 1000 + 30)
    with open(args.trace, "wb") as out:
        subprocess.run(adb + ["exec-out", "cat", DEVICE_TRACE], stdout=out, check=True, timeout=120)
    shell("rm", "-f", DEVICE_TRACE)
    if args.trace.stat().st_size == 0:
        raise SystemExit("Empty trace. Check that perfetto is allowed on the device.")


def rows(tp, sql):
    return list(tp.query(sql))


def analyze(trace, package):
    try:
        from perfetto.trace_processor import TraceProcessor
    except ImportError:
        raise SystemExit("Install the analyzer first: pip install perfetto")
    tp = TraceProcessor(trace=str(trace))
    pkg = package.replace("'", "''")
    main_thread = f"""
        FROM slice s JOIN thread_track tt ON s.track_id = tt.id JOIN thread t USING (utid)
        JOIN process p USING (upid) WHERE p.name = '{pkg}' AND t.tid = p.pid"""
    delivers = rows(tp, f"SELECT s.ts, s.name {main_thread} AND s.name GLOB 'deliverInputEvent*' ORDER BY s.ts")
    frames = rows(tp, f"SELECT s.ts, s.dur, s.name {main_thread} AND s.name GLOB 'Choreographer#doFrame*' ORDER BY s.ts")
    actual = rows(tp, f"""SELECT a.ts, a.dur, a.name, a.jank_type FROM actual_frame_timeline_slice a
        JOIN process p USING (upid) WHERE p.name = '{pkg}' ORDER BY a.ts""")
    # eventTimeNano is CLOCK_MONOTONIC; trace timestamps use BOOTTIME. They differ after standby.
    clocks = rows(tp, """SELECT snapshot_id, clock_name, clock_value FROM clock_snapshot
        WHERE clock_name IN ('BOOTTIME', 'MONOTONIC')""")
    tp.close()
    snapshot = {}
    for c in clocks:
        snapshot.setdefault(c.snapshot_id, {})[c.clock_name] = c.clock_value
    offsets = [s["BOOTTIME"] - s["MONOTONIC"] for s in snapshot.values() if len(s) == 2]
    if not offsets:
        raise SystemExit("No BOOTTIME/MONOTONIC clock snapshot in the trace.")
    offset = offsets[0]
    if not delivers:
        raise SystemExit("No deliverInputEvent slices. Is the package name right and the app focused?")
    if not actual:
        raise SystemExit("No FrameTimeline data (Android 12+ required).")

    # Without eventTimeNano (older Android, inner stages) fall back to the delivery time.
    if any(EVENT_TIME.search(d.name) for d in delivers):
        delivers = [d for d in delivers if EVENT_TIME.search(d.name)]
    presses, last_event = [], None
    for d in delivers:
        match = EVENT_TIME.search(d.name)
        event = int(match[1]) + offset if match else d.ts
        if last_event is None or event - last_event > GROUP_GAP_NS:
            presses.append((event, d.ts, bool(match)))
        last_event = event

    by_token = {a.name: a for a in actual}
    results = []
    for event, delivered, exact in presses:
        frame = next((f for f in frames if f.ts + f.dur > delivered), None)
        if frame is None:
            continue
        vsync = VSYNC.search(frame.name)
        shown = by_token.get(vsync[1]) if vsync else None
        if shown is None:  # Frame dropped or token missing: next presented frame of the app.
            shown = next((a for a in actual if a.ts >= frame.ts), None)
        if shown is None:
            continue
        follow = [a for a in actual if shown.ts <= a.ts < shown.ts + 500_000_000]
        # "Prediction Error"/"Buffer Stuffing" also mark smooth frames (always on AVD); count app misses only.
        janky = sum(1 for a in follow if "App Deadline Missed" in (a.jank_type or ""))
        results.append({
            "latency": (shown.ts + shown.dur - event) / 1e6,
            "dispatch": (delivered - event) / 1e6,
            "exact": exact, "follow": len(follow), "janky": janky,
        })
    return results


def percentile(values, q):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, round(q * (len(ordered) - 1)))]


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", help="device to capture from; omit with --analyze-only")
    parser.add_argument("--package", choices=("app.plasmatv.tv", "app.plasmatv.tv.debug"), default="app.plasmatv.tv")
    parser.add_argument("--scenario", choices=KEYS, default="vertical")
    parser.add_argument("--pairs", type=int, default=5)
    parser.add_argument("--pause", type=float, default=0.9, help="seconds after every key event")
    parser.add_argument("--trace", type=Path, required=True, help="trace file to write (or read with --analyze-only)")
    parser.add_argument("--analyze-only", action="store_true")
    args = parser.parse_args()
    if not args.analyze_only:
        if not args.serial:
            parser.error("--serial is required for capture")
        if args.trace.exists():
            parser.error(f"{args.trace} exists; choose a new path")
        capture(args, ["adb", "-s", args.serial])
    results = analyze(args.trace, args.package)
    if not results:
        raise SystemExit("No key press could be matched to a presented frame.")
    print("press,latency_ms,dispatch_ms,frames_500ms,app_missed_500ms,event_time")
    for i, r in enumerate(results, 1):
        print(f"{i},{r['latency']:.1f},{r['dispatch']:.1f},{r['follow']},{r['janky']},"
              f"{'event' if r['exact'] else 'delivery'}")
    latency = [r["latency"] for r in results]
    print(f"# presses={len(latency)} p50={statistics.median(latency):.1f} "
          f"p95={percentile(latency, .95):.1f} max={max(latency):.1f} ms (target p95 <= 100)", file=sys.stderr)
    if not all(r["exact"] for r in results):
        print("# some presses lack eventTimeNano; their latency starts at app delivery", file=sys.stderr)


if __name__ == "__main__":
    main()
