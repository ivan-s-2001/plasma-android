#!/usr/bin/env python3
"""Disposable emulator probe. Run after assembleDebug/assembleDebugAndroidTest.

Starts a real Go server with a random ephemeral password and isolated database.
Does not start/stop the emulator: the caller owns its assigned instance.
"""
import argparse
import os
import secrets
import subprocess
import tempfile
import time

parser = argparse.ArgumentParser()
parser.add_argument("--binary", required=True)
parser.add_argument("--serial", required=True)
parser.add_argument("--port", type=int, default=18081)
args = parser.parse_args()
started = time.monotonic()
password = secrets.token_urlsafe(30)
with tempfile.TemporaryDirectory(prefix="plasma-tv-probe-") as data:
    env = dict(os.environ, PLASMA_SYNC_PASSWORD=password, PLASMA_SYNC_ADDR=f":{args.port}",
               PLASMA_SYNC_DATA_DIR=data, PLASMA_SYNC_MDNS="true")
    server = subprocess.Popen([args.binary], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(2)
        if server.poll() is not None:
            raise RuntimeError("Probe server did not start")
        for apk in ["legacy/app-tv/build/outputs/apk/debug/app-tv-debug.apk",
                    "legacy/app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk"]:
            subprocess.run(["adb", "-s", args.serial, "install", "-r", apk], check=True)
        result = subprocess.run(["adb", "-s", args.serial, "shell", "am", "instrument", "-w",
                                 "-e", "address", f"http://10.0.2.2:{args.port}/", "-e", "password", password,
                                 "app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.settings.PlasmaSyncProbe"],
                                capture_output=True, text=True, timeout=150)
        print(result.stdout.replace(password, "<redacted>"))
        if result.returncode or "INSTRUMENTATION_CODE: 0" not in result.stdout:
            raise RuntimeError("Plasma Sync instrumentation failed")
    finally:
        server.terminate()
        try:
            server.wait(timeout=25)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait()
print(f"Probe passed in {time.monotonic() - started:.1f}s")
