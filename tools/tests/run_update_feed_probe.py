"""Serve a signed local HTTPS feed to the installed debug APK and instrumentation on tv34."""
import argparse
import base64
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import runpy
import ssl
import subprocess
import tempfile
from threading import Thread


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('serial', help='adb serial of tv34')
    parser.add_argument('screenshot', type=Path)
    args = parser.parse_args()
    adb = ['adb', '-s', args.serial]
    assert subprocess.check_output([*adb, 'emu', 'avd', 'name'], text=True).splitlines()[0] == 'tv34'
    tools = Path(__file__).resolve().parents[1]
    release = runpy.run_path(str(tools / 'release.py'))
    manifest_tool = runpy.run_path(str(tools / 'services-manifest.py'))
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        feed_key = root / 'feed.pem'
        tls_key = root / 'tls.pem'
        cert = root / 'cert.pem'
        subprocess.run(['openssl', 'genpkey', '-algorithm', 'ED25519', '-out', feed_key], check=True)
        pub = subprocess.check_output(['openssl', 'pkey', '-in', feed_key, '-pubout', '-outform', 'DER'])[-32:]
        subprocess.run(['openssl', 'req', '-new', '-x509', '-newkey', 'rsa:2048', '-noenc', '-days', '1',
                        '-subj', '/CN=localhost', '-addext', 'subjectAltName=IP:127.0.0.1',
                        '-keyout', tls_key, '-out', cert], check=True, stderr=subprocess.DEVNULL)
        apks = root / 'apks'
        apks.mkdir()
        for name in release['asset_names']('9.8.7'):
            (apks / name).write_bytes(name.encode())
        release['prepare_feed'](root, '9.8.7',
                                {'publishedAt': '2026-12-20T10:00:00Z', 'body': '- Локальный фид проверен'},
                                apks=apks, issued='2026-12-20T10:00:00Z', key=feed_key,
                                manifest_tool=manifest_tool, public_key=pub)
        pages = root / 'pages'
        manifest_tool['publish_dir'](root / 'update.json', pages, pub)
        with ThreadingHTTPServer(('127.0.0.1', 0), partial(SimpleHTTPRequestHandler, directory=pages)) as server:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(cert, tls_key)
            server.socket = tls.wrap_socket(server.socket, server_side=True)
            Thread(target=server.serve_forever, daemon=True).start()
            address = f'tcp:{server.server_port}'
            remote_port = subprocess.check_output([*adb, 'reverse', 'tcp:0', address], text=True).strip()
            try:
                app = 'app.plasmatv.tv.debug'
                encoded_cert = base64.b64encode(ssl.PEM_cert_to_DER_cert(cert.read_text())).decode()
                output = subprocess.check_output([
                    *adb, 'shell', 'am', 'instrument', '-w', '-e', 'port', remote_port,
                    '-e', 'certificate', encoded_cert, '-e', 'publicKey', base64.b64encode(pub).decode(),
                    f'{app}.test/app.plasmatv.tv.ui.update.UpdateFeedProbe',
                ], text=True, timeout=90)
                print(output)
                if 'INSTRUMENTATION_CODE: -1' not in output or 'passed=' not in output:
                    raise SystemExit('update offer probe failed')
                with args.screenshot.open('wb') as screenshot:
                    subprocess.run([*adb, 'exec-out', 'run-as', app, 'cat', 'cache/update-feed-probe.png'],
                                   stdout=screenshot, check=True)
            finally:
                subprocess.run([*adb, 'reverse', '--remove', f'tcp:{remote_port}'], check=True)
                server.shutdown()


if __name__ == '__main__':
    main()
