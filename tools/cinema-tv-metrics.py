#!/usr/bin/env python3
"""Read-only, local ADB measurements on an explicitly selected physical TV.

No app installation, settings changes, logcat dump, screenshots, history, API keys
or media URLs are collected. Start the intended playback scenario independently.
The resulting PSS measurements are process memory (not a decoder or GPU total).
"""
import argparse
import csv
import re
import subprocess
import sys
import time

PACKAGE = "app.plasmatv.cinema"
PROCESS = re.compile(r"\*\*\s*MEMINFO in pid\s+(\d+)\s+\[([^\]]+)\]\s*\*\*")


def parse_pss(text, package=PACKAGE):
    result = {}
    chunks = PROCESS.split(text)
    for i in range(1, len(chunks), 3):
        _, process, body = chunks[i:i + 3]
        if process != package and not process.startswith(package + ":"):
            continue
        pss = re.search(r"TOTAL PSS:\s*(\d+)", body)
        if pss is None:
            # Android builds with the older summary print a table TOTAL row.
            pss = re.search(r"^\s*TOTAL\s+(\d+)\s+\d+\s+\d+", body, re.MULTILINE)
        if pss is not None:
            result[process] = int(pss.group(1))
    return result


def adb(serial, *args):
    try:
        return subprocess.check_output(
            ["adb", "-s", serial, *args], text=True, timeout=30, stderr=subprocess.PIPE
        )
    except FileNotFoundError as e:
        raise RuntimeError("ADB is not installed on this computer.") from e
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as e:
        raise RuntimeError("ADB did not answer; check the selected TV and debugging connection.") from e


def parse_device(meminfo, package_info, abi):
    total = re.search(r"^MemTotal:\s*(\d+)\s+kB", meminfo, re.MULTILINE)
    version = re.search(r"^\s*versionName=([^\s]+)", package_info, re.MULTILINE)
    code = re.search(r"^\s*versionCode=(\d+)", package_info, re.MULTILINE)
    if not version or not code:
        raise RuntimeError("Plasma Cinema release is not installed on the selected TV.")
    return int(total.group(1)) if total else None, version.group(1), int(code.group(1)), abi.strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="exact serial from adb devices")
    parser.add_argument("--seconds", type=int, default=60, help="sampling duration (1..3600 seconds)")
    parser.add_argument("--interval", type=int, default=5, help="sampling interval (1..60 seconds)")
    args = parser.parse_args()
    if not 1 <= args.seconds <= 3600 or not 1 <= args.interval <= 60:
        parser.error("seconds must be 1..3600 and interval 1..60")
    try:
        if adb(args.serial, "get-state").strip() != "device":
            raise RuntimeError("The selected TV is not connected.")
        if args.serial.startswith("emulator-"):
            print("Emulator detected: results are not a physical TV test.", file=sys.stderr)
        ram, version, code, abi = parse_device(
            adb(args.serial, "shell", "cat", "/proc/meminfo"),
            adb(args.serial, "shell", "dumpsys", "package", PACKAGE),
            adb(args.serial, "shell", "getprop", "ro.product.cpu.abilist"),
        )
        print(f"Plasma {version} ({code}), RAM KiB {ram}, ABI {abi}", file=sys.stderr)
        writer = csv.writer(sys.stdout)
        writer.writerow(["elapsed_s", "version", "version_code", "device_ram_kib",
                         "main_pss_kib", "other_app_pss_kib", "total_app_pss_kib", "process_count"])
        start = time.monotonic()
        any_samples = False
        while True:
            elapsed = time.monotonic() - start
            pss = parse_pss(adb(args.serial, "shell", "dumpsys", "meminfo", PACKAGE))
            if pss:
                main = pss.get(PACKAGE)
                other = sum(value for process, value in pss.items() if process != PACKAGE)
                writer.writerow([round(elapsed, 2), version, code, ram,
                                 main if main is not None else "", other, sum(pss.values()), len(pss)])
                any_samples = True
            else:
                # A dead or not-yet-started process is missing data, not zero memory.
                writer.writerow([round(elapsed, 2), version, code, ram, "", "", "", 0])
            sys.stdout.flush()
            remaining = args.seconds - (time.monotonic() - start)
            if remaining <= 0:
                break
            time.sleep(min(args.interval, remaining))
        if not any_samples:
            raise RuntimeError("No Plasma process was measured. Open the app and repeat the check.")
    except RuntimeError as err:
        print(f"Measurement stopped: {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
