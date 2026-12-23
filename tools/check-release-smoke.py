#!/usr/bin/env python3
"""Release smoke check: the R8 output must keep the surfaces that load by name.

Run `cd legacy && ./gradlew :app-tv:assembleRelease` first. The tool parses mapping.txt/usage.txt and
fails when the embedded engine's JNI payloads or the sync serializers were stripped
or renamed away — the class of release-only breakage the debug build cannot catch.
With --serial emulator-XXXX it also installs the APK (adding x86/x86_64 libraries
from the debug build when the emulator cannot run the ARM-only release splits),
launches the app and asserts the process stays alive without fatal class errors.
"""
import argparse
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
MAPPING = ROOT / 'legacy/app-tv/build/outputs/mapping/release/mapping.txt'
USAGE = ROOT / 'legacy/app-tv/build/outputs/mapping/release/usage.txt'
APK = ROOT / 'legacy/app-tv/build/outputs/apk/release/app-tv-universal-release-unsigned.apk'
DEBUG_APK = ROOT / 'legacy/app-tv/build/outputs/apk/debug/app-tv-debug.apk'

# Loaded from native code or looked up by name: renaming any of these breaks at
# runtime while the debug build keeps working.
KEEP_BY_NAME = [
    'com.nuvio.engine.internal.NativeEventPayload',
    'com.nuvio.engine.internal.NativeFilePayload',
    'com.nuvio.engine.internal.NativeFilesPayload',
    'com.nuvio.engine.internal.NativeBridge',
]

# Compile-time serializer entry points of the sync protocol; their $$serializer
# classes and Companion.serializer() members must survive minification.
SYNC_SERIALIZERS = [
    'app.plasmatv.core.sync.Event',
    'app.plasmatv.core.sync.Packet',
    'app.plasmatv.core.sync.ProviderStatus',
    'app.plasmatv.core.sync.Snapshot',
    'app.plasmatv.core.sync.RouteConnection$Link',
    'app.plasmatv.providers.sync.objectstore.CloudFileWire$Envelope',
    'app.plasmatv.providers.sync.objectstore.CloudFolderDestination$Head',
    'app.plasmatv.providers.sync.objectstore.CloudPublication',
    'app.plasmatv.providers.sync.objectstore.OAuthGrant',
]


def check_mapping():
    if not MAPPING.exists():
        sys.exit(f'FAIL: {MAPPING} not found — run `cd legacy && ./gradlew :app-tv:assembleRelease` first')
    text = MAPPING.read_text(encoding='utf-8', errors='replace')
    usage = USAGE.read_text(encoding='utf-8', errors='replace') if USAGE.exists() else ''
    problems = []
    for name in KEEP_BY_NAME:
        match = re.search(rf'^{re.escape(name)} -> ([^:\n]+):', text, re.MULTILINE)
        if not match:
            problems.append(f'{name} is absent from the release mapping')
        elif match.group(1) != name:
            problems.append(f'{name} was renamed to {match.group(1)}')
    for name in SYNC_SERIALIZERS:
        for suffix in ('$$serializer', '$Companion'):
            entry = f'{name}{suffix}'
            if not re.search(rf'^{re.escape(entry)} -> ', text, re.MULTILINE):
                problems.append(f'{entry} is absent from the release mapping')
        block = re.search(rf'^{re.escape(name)}\$Companion -> [^:\n]+:\n((?:[ #].*\n?)*)', text, re.MULTILINE)
        if not block or 'serializer' not in block.group(1):
            problems.append(f'{name}.Companion lost its serializer() member')
    for name in KEEP_BY_NAME + [c for c in SYNC_SERIALIZERS]:
        if re.search(rf'^{re.escape(name)} -> R8\$\$REMOVED\$\$CLASS', text, re.MULTILINE):
            problems.append(f'{name} was removed by R8')
    if problems:
        sys.exit('FAIL: the release build strips a load-by-name surface:\n  - ' + '\n  - '.join(problems))
    print('mapping OK: engine JNI payloads and sync serializers survived R8')


def adb(serial, *args, timeout=60):
    result = subprocess.run(['adb', '-s', serial, *args], capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f'{serial}: adb {" ".join(args[:2])} failed: {result.stderr.strip()[-200:]}')
    return result.stdout


def runtime(serial):
    import zipfile, os, tempfile
    with tempfile.TemporaryDirectory() as work:
        out = os.path.join(work, 'release-x86.apk')
        with zipfile.ZipFile(out, 'w') as zo:
            with zipfile.ZipFile(DEBUG_APK) as zd:
                for info in zd.infolist():
                    if info.filename.startswith('lib/x86/') or info.filename.startswith('lib/x86_64/'):
                        zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                        zi.compress_type = zipfile.ZIP_STORED
                        zo.writestr(zi, zd.read(info.filename))
            with zipfile.ZipFile(APK) as zr:
                for info in zr.infolist():
                    if info.filename.startswith('META-INF/') and (
                            info.filename.endswith(('.SF', '.RSA', '.DSA', '.EC')) or
                            info.filename == 'META-INF/MANIFEST.MF'):
                        continue
                    zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                    zi.compress_type = info.compress_type
                    zo.writestr(zi, zr.read(info.filename))
        build_tools = sorted((pathlib.Path.home() / 'Android/Sdk/build-tools').glob('*'))[-1]
        aligned = os.path.join(work, 'aligned.apk')
        subprocess.run([str(build_tools / 'zipalign'), '-f', '-p', '4', out, aligned], check=True)
        signed = os.path.join(work, 'signed.apk')
        keystore = pathlib.Path.home() / '.android/debug.keystore'
        subprocess.run([str(build_tools / 'apksigner'), 'sign', '--ks', str(keystore),
                        '--ks-pass', 'pass:android', '--key-pass', 'pass:android',
                        '--out', signed, aligned], check=True)
        print(adb(serial, 'install', '-r', signed, timeout=240).strip())
    adb(serial, 'logcat', '-c')
    adb(serial, 'shell', 'am', 'start', '-W', '-n', 'app.plasmatv.tv/app.plasmatv.tv.MainActivity')
    import time
    time.sleep(10)
    pid = adb(serial, 'shell', 'pidof', 'app.plasmatv.tv').strip()
    if not pid:
        sys.exit('FAIL: the release app is not running 10 s after launch')
    log = adb(serial, 'logcat', '-d', '--pid', pid)
    fatal = [line for line in log.splitlines()
             if re.search(r'ClassNotFound|NoSuchMethod|SerializationException|FATAL EXCEPTION', line)]
    if fatal:
        sys.exit('FAIL: fatal errors in the release log:\n' + '\n'.join(fatal[:10]))
    print(f'runtime OK: release app pid {pid}, no class/serializer errors in logcat')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', help='an emulator serial; also installs, launches and watches the release app')
    args = parser.parse_args()
    check_mapping()
    if args.serial:
        if not args.serial.startswith('emulator-'):
            sys.exit('FAIL: use a test emulator serial')
        if not APK.exists() or not DEBUG_APK.exists():
            sys.exit('FAIL: build both `cd legacy && ./gradlew :app-tv:assembleDebug :app-tv:assembleRelease` first')
        runtime(args.serial)


if __name__ == '__main__':
    main()
