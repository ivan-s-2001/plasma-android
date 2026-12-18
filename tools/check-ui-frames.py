#!/usr/bin/env python3
"""Measure D-pad round trips from the first poster of a populated home row."""
import argparse
from pathlib import Path
import re
import subprocess


KEYS = {"vertical": (20, 19), "horizontal": (22, 21), "rail": (21, 22)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--package", choices=("app.plasmatv.tv", "app.plasmatv.tv.debug"),
                        default="app.plasmatv.tv")
    parser.add_argument("--scenario", choices=KEYS, required=True)
    parser.add_argument("--output", type=Path, required=True, help="new directory for raw gfxinfo")
    args = parser.parse_args()
    adb = ["adb", "-s", args.serial, "shell"]

    def shell(*command):
        return subprocess.check_output(adb + list(command), text=True, timeout=60)

    def check_activity():
        activities = shell("dumpsys", "activity", "activities")
        if not any(args.package + "/" in line and "ResumedActivity" in line for line in activities.splitlines()):
            raise SystemExit("Open the selected package on Home before measuring.")

    check_activity()
    args.output.mkdir(parents=True, exist_ok=False)
    first, second = KEYS[args.scenario]
    print("run,janky,total,janky_pct,p50_ms,p95_ms,p99_ms,gpu_p50_ms,gpu_p95_ms", flush=True)
    for run in ("warmup", "1", "2", "3"):
        check_activity()
        shell("dumpsys", "gfxinfo", args.package, "reset")
        shell(f"for i in 1 2 3 4 5; do input keyevent {first}; sleep .9; input keyevent {second}; sleep .9; done")
        report = shell("dumpsys", "gfxinfo", args.package, "framestats")
        (args.output / f"{run}.txt").write_text(report)
        check_activity()
        fields = ["Janky frames", "Total frames rendered", "50th percentile", "95th percentile", "99th percentile"]
        values = [re.search(rf"^{field}: (\d+)", report, re.MULTILINE) for field in fields]
        if not all(values):
            raise SystemExit(f"Incomplete gfxinfo on run {run}. Inspect the saved report.")
        janky, total, p50, p95, p99 = (int(match[1]) for match in values)
        # GPU time per frame (Android 12+). Budget on the owner's Mali-G52: <= 10 ms (see docs/27).
        gpu = [re.search(rf"^{q}th gpu percentile: (\d+)ms", report, re.MULTILINE) for q in (50, 95)]
        gpu50, gpu95 = (m[1] if m else "" for m in gpu)
        if total == 0:
            raise SystemExit(f"No frames on run {run}. Check the screen and focus.")
        print(f"{run},{janky},{total},{100 * janky / total:.2f},{p50},{p95},{p99},{gpu50},{gpu95}", flush=True)


if __name__ == "__main__":
    main()
