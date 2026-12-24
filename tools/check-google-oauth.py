#!/usr/bin/env python3
"""Isolated OAuth HTTP/Keystore + runtime probes on test emulators. No real Google credentials required.
Build debug and androidTest APK first. This stops only the selected emulators' debug Plasma TV app.
"""
import argparse
import concurrent.futures
import pathlib
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[1]
APP = 'app.plasmatv.tv.debug'


def adb(serial, *args):
    result = subprocess.run(['adb', '-s', serial, *args], capture_output=True, text=True, timeout=45)
    if result.returncode:
        raise RuntimeError(f'{serial}: adb failed: {result.stderr[-300:]}')
    return result.stdout


def check(serial):
    if not serial.startswith('emulator-'):
        raise ValueError('Use a test emulator serial')
    try:
        for name in ['legacy/app-tv/build/outputs/apk/debug/app-tv-debug.apk',
                     'legacy/app-tv/build/outputs/apk/androidTest/debug/app-tv-debug-androidTest.apk']:
            assert 'Success' in adb(serial, 'install', '--no-streaming', '-r', str(ROOT / name))
        api = adb(serial, 'shell', 'getprop', 'ro.build.version.sdk').strip()
        for phase in ['flow', 'persist', 'restore']:
            if phase == 'restore':
                adb(serial, 'shell', 'am', 'force-stop', APP)
            output = adb(serial, 'shell', 'am', 'instrument', '-w', '-e', 'phase', phase,
                         APP + '.test/app.plasmatv.tv.playback.GoogleOAuthProbe')
            if f'GoogleOAuthProbe {phase} PASS' not in output:
                raise RuntimeError(f'{serial}/{phase}: {output[-700:]}')
            print(f'API{api} OAuth {phase}: PASS', flush=True)
        output = adb(serial, 'shell', 'am', 'instrument', '-w',
                     APP + '.test/app.plasmatv.tv.playback.SyncRuntimeProbe')
        if 'SyncRuntimeProbe PASS' not in output:
            raise RuntimeError(f'{serial}/runtime: {output[-700:]}')
        print(f'API{api} cloud exchange, replacement and offline writes: PASS', flush=True)
    finally:
        adb(serial, 'shell', 'am', 'force-stop', APP)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', action='append', default=None)
    args = parser.parse_args()
    devices = args.serial or ['emulator-5554', 'emulator-5556']
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        list(pool.map(check, devices))
    print('GOOGLE OAUTH EMULATOR CHECKS PASSED (synthetic HTTP service, no live Google grant)', flush=True)


if __name__ == '__main__':
    main()
