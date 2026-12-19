#!/usr/bin/env python3
"""Build, sign and upload a Plasma release to GitHub Releases, where installed apps look for updates.

    python3 tools/release.py --notes notes.md            # build and sign into local/release/vX.Y.Z
    python3 tools/release.py --notes notes.md --draft    # the same, then upload a draft release
    gh release edit vX.Y.Z -R plasma-media/plasma-android --draft=false   # publish: apps start offering it

The version is `appVersion` in app-tv/build.gradle.kts. The notes become the release description; the app shows its
first three list items in the update dialog and the whole text under «Что нового».

The signing key lives outside the repository. PLASMA_SIGNING (default ~/.config/plasma-release/signing.properties) names
a properties file with storeFile, storePassword, keyAlias, keyPassword and certSha256, the SHA-256 of the certificate.
Android installs an update only when it is signed with the same key, so certSha256 stops a release with another one.
"""
import argparse
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
REPOSITORY = 'plasma-media/plasma-android'
OUTPUT = ROOT / 'app-tv/build/outputs/apk/release'
ABIS = ('arm64-v8a', 'armeabi-v7a', 'universal')


def fail(message):
    sys.exit(f'FAIL: {message}')


def run(*command, **options):
    return subprocess.run([str(part) for part in command], cwd=ROOT, check=True, text=True, **options)


def output(*command):
    return run(*command, stdout=subprocess.PIPE).stdout


def app_version():
    text = (ROOT / 'app-tv/build.gradle.kts').read_text(encoding='utf-8')
    match = re.search(r'^val appVersion = "((?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2})"$', text, re.MULTILINE)
    return match.group(1) if match else fail('appVersion not found in app-tv/build.gradle.kts')


def build_tools():
    sdk = os.environ.get('ANDROID_HOME') or pathlib.Path.home() / 'Android/Sdk'
    found = [d for d in pathlib.Path(sdk, 'build-tools').glob('*') if re.fullmatch(r'[\d.]+', d.name)]
    if not found:
        fail(f'no build-tools in {sdk}')
    return max(found, key=lambda d: [int(part) for part in d.name.split('.')])


def signing():
    path = pathlib.Path(os.environ.get('PLASMA_SIGNING') or pathlib.Path.home() / '.config/plasma-release/signing.properties')
    if not path.is_file():
        fail(f'{path} not found: the release key is not set up')
    lines = [line.strip() for line in path.read_text(encoding='utf-8').splitlines()]
    values = dict(line.split('=', 1) for line in lines if '=' in line and not line.startswith('#'))
    missing = [k for k in ('storeFile', 'storePassword', 'keyAlias', 'keyPassword', 'certSha256') if not values.get(k)]
    if missing:
        fail(f'{path}: no {", ".join(missing)}')
    return values


def sign(tools, key, source, target):
    aligned = target.with_suffix('.aligned')
    run(tools / 'zipalign', '-f', '-P', '16', '4', source, aligned)
    # Passwords go through the environment: command lines are visible to other processes.
    run(tools / 'apksigner', 'sign', '--ks', key['storeFile'], '--ks-key-alias', key['keyAlias'],
        '--ks-pass', 'env:PLASMA_STORE_PASSWORD', '--key-pass', 'env:PLASMA_KEY_PASSWORD',
        '--v4-signing-enabled', 'false', '--out', target, aligned,
        env={**os.environ, 'PLASMA_STORE_PASSWORD': key['storePassword'], 'PLASMA_KEY_PASSWORD': key['keyPassword']})
    aligned.unlink()


def check(tools, key, apk, version):
    certificates = re.findall(r'certificate SHA-256 digest: ([0-9a-f]{64})',
                              output(tools / 'apksigner', 'verify', '--print-certs', apk))
    if set(certificates) != {key['certSha256'].replace(':', '').lower()}:
        fail(f'{apk.name}: signed with another certificate')
    badging = output(tools / 'aapt2', 'dump', 'badging', apk).splitlines()[0]
    if "name='app.plasmatv.tv'" not in badging or f"versionName='{version}'" not in badging:
        fail(f'{apk.name}: unexpected package: {badging}')
    print(f'{apk.name}  {apk.stat().st_size / 1e6:.1f} MB  sha256 {hashlib.sha256(apk.read_bytes()).hexdigest()}')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--notes', required=True, type=pathlib.Path, help='Markdown release description')
    parser.add_argument('--draft', action='store_true', help='upload as a draft; nobody is offered it until published')
    args = parser.parse_args()

    version = app_version()
    tag = f'v{version}'
    notes = args.notes.resolve()
    if not notes.is_file() or not re.search(r'^\s*[-*] \S', notes.read_text(encoding='utf-8'), re.MULTILINE):
        fail('the notes need at least one list item («- …»): the update dialog shows them')
    if output('git', 'status', '--porcelain').strip():
        fail('uncommitted changes: the release must match a commit')
    key = signing()
    tools = build_tools()
    commit = output('git', 'rev-parse', 'HEAD').strip()
    if args.draft:
        tags = output('gh', 'api', f'repos/{REPOSITORY}/releases', '--paginate', '--jq', '.[].tag_name').split()
        if tag in tags:
            fail(f'{tag} already exists in {REPOSITORY}: raise appVersion')
        if subprocess.run(['gh', 'api', f'repos/{REPOSITORY}/commits/{commit}', '--silent'],
                          capture_output=True).returncode:
            fail(f'commit {commit[:8]} is not on GitHub: push it first')

    run(sys.executable, ROOT / 'tools/services-manifest.py', 'sign')
    run(ROOT / 'gradlew', '--no-daemon', ':app-tv:assembleRelease')
    run(sys.executable, ROOT / 'tools/check-release-smoke.py')
    target = ROOT / 'local/release' / tag
    shutil.rmtree(target, ignore_errors=True)
    target.mkdir(parents=True)
    apks = []
    for abi in ABIS:
        apk = target / f'plasma-{version}-{abi}.apk'
        sign(tools, key, OUTPUT / f'app-tv-{abi}-release-unsigned.apk', apk)
        check(tools, key, apk, version)
        apks.append(apk)
    print(f'Signed: {target}')
    if not args.draft:
        return
    run('gh', 'release', 'create', tag, '-R', REPOSITORY, '--draft', '--target', commit,
        '--title', f'Plasma {version}', '--notes-file', notes, *apks)
    if output('gh', 'api', f'repos/{REPOSITORY}', '--jq', '.private').strip() == 'true':
        print(f'WARNING: {REPOSITORY} is private, installed apps get 404 and will not see any release')
    print(f'Draft uploaded. Publish: gh release edit {tag} -R {REPOSITORY} --draft=false')


if __name__ == '__main__':
    main()
