#!/usr/bin/env python3
"""Build, sign and publish a Plasma release and its signed update feed.

    python3 tools/release.py --notes notes.md            # build and sign into local/release/vX.Y.Z
    python3 tools/release.py --notes notes.md --draft    # the same, then upload a draft release
    python3 tools/release.py --publish                   # publish the existing draft for appVersion, then the feed
    python3 tools/release.py --notes notes.md --draft --publish  # build, upload the draft, publish, then update the feed

The version is `appVersion` in legacy/app-tv/build.gradle.kts. The notes become the release description; the app shows its
first three list items in the update dialog and the whole text under «Что нового».

The signing key lives outside the repository. PLASMA_SIGNING (default ~/.config/plasma-release/signing.properties) names
a properties file with storeFile, storePassword, keyAlias, keyPassword and certSha256, the SHA-256 of the certificate.
Android installs an update only when it is signed with the same key, so certSha256 stops a release with another one.
"""
import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
import pathlib
import re
import runpy
import shutil
import subprocess
import sys
import tempfile
from urllib.parse import quote

ROOT = pathlib.Path(__file__).resolve().parents[1]
LEGACY = ROOT / 'legacy'
REPOSITORY = 'plasma-media/plasma-android'
SERVICES_REPOSITORY = 'plasma-media/services'
MANIFEST_TOOL = ROOT / 'tools/services-manifest.py'
OUTPUT = LEGACY / 'app-tv/build/outputs/apk/release'
ABIS = ('arm64-v8a', 'armeabi-v7a', 'universal')


def fail(message):
    sys.exit(f'FAIL: {message}')


def run(*command, **options):
    return subprocess.run([str(part) for part in command], cwd=ROOT, check=True, text=True, **options)


def output(*command):
    return run(*command, stdout=subprocess.PIPE).stdout


def app_version():
    text = (LEGACY / 'app-tv/build.gradle.kts').read_text(encoding='utf-8')
    match = re.search(r'^val appVersion = "((?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2})"$', text, re.MULTILINE)
    return match.group(1) if match else fail('appVersion not found in legacy/app-tv/build.gradle.kts')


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
    print(f'{apk.name}  {apk.stat().st_size / 1e6:.1f} MB  sha256 {apk_sha256(apk)}')


def apk_sha256(path):
    with path.open('rb') as apk:
        return hashlib.file_digest(apk, 'sha256').hexdigest()


def release_details(tag):
    return json.loads(output('gh', 'release', 'view', tag, '-R', REPOSITORY, '--json',
                             'tagName,isDraft,isPrerelease,createdAt,publishedAt,body,assets'))


def asset_names(version):
    return {f'plasma-{version}-{abi}.apk': abi for abi in ABIS}


def prepare_feed(directory, version, release, apks, issued, key, manifest_tool, public_key=None):
    tag = f'v{version}'
    assets = []
    for name, abi in asset_names(version).items():
        apk = apks / name
        assets.append(dict(name=name, abi=abi, size=apk.stat().st_size, sha256=apk_sha256(apk),
                           url=f'https://github.com/{REPOSITORY}/releases/download/{tag}/{quote(name)}'))
    feed = dict(version=version, tag=tag, date=release['publishedAt'], notes=release['body'], issued=issued, apks=assets)
    manifest = directory / 'update.json'
    manifest.write_text(json.dumps(feed, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    options = {} if public_key is None else {'public_key': public_key}
    manifest_tool['sign'](manifest, key, **options)
    return manifest


def publish(version):
    tag = f'v{version}'
    draft = release_details(tag)
    if draft['tagName'] != tag or not draft['isDraft'] or draft['isPrerelease']:
        fail(f'{tag} must be a stable draft in {REPOSITORY}')
    if output('gh', 'api', f'repos/{REPOSITORY}', '--jq', '.private').strip() != 'false':
        fail(f'{REPOSITORY} must be public for installed apps to download APKs')
    manifest_key = os.environ.get('PLASMA_SERVICES_KEY')
    if not manifest_key:
        fail('PLASMA_SERVICES_KEY must point to the manifest signing key')
    manifest_tool = runpy.run_path(str(MANIFEST_TOOL))
    tools, apk_key = build_tools(), signing()
    with tempfile.TemporaryDirectory() as tmp:
        staging = pathlib.Path(tmp)
        apks = staging / 'apks'
        apks.mkdir()
        expected = asset_names(version)
        run('gh', 'release', 'download', tag, '-R', REPOSITORY, '--dir', apks,
            *(part for name in expected for part in ('--pattern', name)))
        for name in expected:
            check(tools, apk_key, apks / name, version)
        identities = {asset['name']: (asset['id'], asset['size']) for asset in draft['assets'] if asset['name'] in expected}
        if {name: size for name, (_, size) in identities.items()} != {name: (apks / name).stat().st_size for name in expected}:
            fail(f'{tag}: draft APK inventory changed')

        pages = staging / 'services'
        run('gh', 'repo', 'clone', SERVICES_REPOSITORY, pages, '--', '--depth', '1', '--branch', 'main')
        previous = pages / 'update.json'
        issued = datetime.now(timezone.utc)
        if previous.exists():
            if not manifest_tool['verify'](previous, pages / 'update.json.sig'):
                fail('the existing update feed signature is invalid')
            prior = json.loads(previous.read_text(encoding='utf-8'))
            if tuple(map(int, version.split('.'))) <= tuple(map(int, prior['version'].split('.'))):
                fail('appVersion must be newer than the published update feed')
            previous_issued = datetime.fromisoformat(prior['issued'].replace('Z', '+00:00'))
            issued = max(issued, previous_issued + timedelta(microseconds=1))
        issued = issued.isoformat().replace('+00:00', 'Z')

        # Check the signing key and material before making the release public.
        prepare_feed(staging, version, {**draft, 'publishedAt': draft['createdAt']}, apks,
                     issued, manifest_key, manifest_tool)
        run('gh', 'release', 'edit', tag, '-R', REPOSITORY, '--draft=false', '--latest')
        try:
            release = release_details(tag)
            public_identities = {asset['name']: (asset['id'], asset['size'])
                                 for asset in release['assets'] if asset['name'] in expected}
            if (release['tagName'] != tag or release['isDraft'] or release['isPrerelease']
                    or not release['publishedAt'] or public_identities != identities):
                fail(f'{tag}: public release confirmation or APK inventory check failed')
            manifest = prepare_feed(staging, version, release, apks, issued, manifest_key, manifest_tool)
            manifest_tool['publish_dir'](manifest, pages)
            run('git', '-C', pages, 'add', '--', 'update.json', 'update.json.sig')
            run('git', '-C', pages, 'commit', '-m', f'Publish update feed for {tag}')
            run('git', '-C', pages, 'push', 'origin', 'HEAD:main')
        except (OSError, ValueError, subprocess.CalledProcessError, SystemExit):
            print(f'{tag}: release edit succeeded, but update feed publication could not be confirmed', file=sys.stderr)
            raise


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--notes', type=pathlib.Path, help='Markdown release description')
    parser.add_argument('--draft', action='store_true', help='upload as a draft; nobody is offered it until published')
    parser.add_argument('--publish', action='store_true',
                        help='publish the appVersion draft, then sign and push the update feed to plasma-media/services')
    args = parser.parse_args()
    if (not args.publish or args.draft) and args.notes is None:
        parser.error('--notes is required when building APKs')
    if args.publish and not args.draft and args.notes is not None:
        parser.error('the existing draft supplies its notes, omit --notes or also pass --draft')

    version = app_version()
    tag = f'v{version}'
    if args.publish and not args.draft:
        publish(version)
        return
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
    run(LEGACY / 'gradlew', '-p', LEGACY, '--no-daemon', ':app-tv:assembleRelease')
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
    if args.publish:
        publish(version)
    else:
        print('Draft uploaded. Publish with tools/release.py --publish')


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        fail(str(exc))
