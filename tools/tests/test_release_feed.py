import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest


TOOLS = Path(__file__).resolve().parents[1]
release = runpy.run_path(str(TOOLS / 'release.py'))
manifest_tool = runpy.run_path(str(TOOLS / 'services-manifest.py'))


class ReleaseFeedTest(unittest.TestCase):
    def test_stage_signed_update_feed_without_gh_or_push(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            key = root / 'key.pem'
            subprocess.run(['openssl', 'genpkey', '-algorithm', 'ED25519', '-out', key], check=True)
            public_key = subprocess.check_output(
                ['openssl', 'pkey', '-in', key, '-pubout', '-outform', 'DER'])[-32:]
            apks = root / 'apks'
            apks.mkdir()
            names = release['asset_names']('9.8.7')
            for name in names:
                (apks / name).write_bytes(name.encode())
            details = {'publishedAt': '2026-12-20T00:00:00Z', 'body': '- Smoke test'}
            issued = '2026-12-20T01:00:00Z'
            manifest = release['prepare_feed'](root, '9.8.7', details, apks, issued,
                                               key, manifest_tool, public_key)
            destination = root / 'pages'
            manifest_tool['publish_dir'](manifest, destination, public_key)
            feed = destination / 'update.json'
            sig = destination / 'update.json.sig'
            self.assertTrue(manifest_tool['verify'](feed, sig, public_key))
            data = json.loads(feed.read_text())
            self.assertEqual(('9.8.7', 'v9.8.7', details['publishedAt'], details['body'], issued),
                             tuple(data[key] for key in ('version', 'tag', 'date', 'notes', 'issued')))
            self.assertEqual(names, {apk['name']: apk['abi'] for apk in data['apks']})
            for apk in data['apks']:
                name = apk['name']
                self.assertEqual(len(name), apk['size'])
                self.assertEqual(hashlib.sha256(name.encode()).hexdigest(), apk['sha256'])
                self.assertEqual(f'https://github.com/plasma-media/plasma-android/releases/download/v9.8.7/{name}',
                                 apk['url'])


if __name__ == '__main__':
    unittest.main()
