#!/usr/bin/env python3
"""Local JacRed fixture + tracker + libtorrent seed. Never edits application/server settings.
Requires the system python-libtorrent package. Serve only a directory of generated files.
"""
import argparse
import hashlib
import json
import pathlib
import socket
import struct
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import quote, urlsplit

import libtorrent as lt


def bencode(value):
    if isinstance(value, int):
        return b'i' + str(value).encode() + b'e'
    if isinstance(value, str):
        value = value.encode()
    if isinstance(value, bytes):
        return str(len(value)).encode() + b':' + value
    if isinstance(value, list):
        return b'l' + b''.join(map(bencode, value)) + b'e'
    return b'd' + b''.join(bencode(k) + bencode(v) for k, v in sorted(value.items())) + b'e'


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('directory', type=pathlib.Path)
parser.add_argument('--advertise-ip', required=True, help='LAN IPv4 reachable from TorrServer')
parser.add_argument('--http-port', type=int, default=28763)
parser.add_argument('--peer-port', type=int, default=28764)
args = parser.parse_args()
root = args.directory.resolve()
socket.inet_aton(args.advertise_ip)
base = f'http://{args.advertise_ip}:{args.http_port}/'
results = []
for path in sorted(root.iterdir()):
    if not path.is_file() or path.suffix not in {".mkv", ".avi"}:
        continue
    data = path.read_bytes()
    piece_size = 262144
    info = {'length': len(data), 'name': path.name, 'piece length': piece_size,
            'pieces': b''.join(hashlib.sha1(data[i:i + piece_size]).digest()
                               for i in range(0, len(data), piece_size))}
    infohash = hashlib.sha1(bencode(info)).hexdigest()
    path.with_suffix('.torrent').write_bytes(bencode({'info': info, 'announce': base + 'announce'}))
    results.append({'Title': 'Plasma synthetic ' + path.stem, 'Size': len(data),
                    'InfoHash': infohash, 'Tracker': 'Local generated fixture',
                    'MagnetUri': f'magnet:?xt=urn:btih:{infohash}&tr=' + quote(base + 'announce', safe='')})
(root / 'test-hashes.json').write_text(json.dumps([r['InfoHash'] for r in results]))
seed = lt.session({'listen_interfaces': f'0.0.0.0:{args.peer_port}', 'enable_dht': False,
                   'enable_lsd': False, 'enable_upnp': False, 'enable_natpmp': False})
for path in root.glob('*.torrent'):
    seed.add_torrent({'ti': lt.torrent_info(str(path)), 'save_path': str(root),
                      'flags': lt.torrent_flags.seed_mode})


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        route = urlsplit(self.path).path
        if route == '/announce':
            body = bencode({'interval': 10, 'peers': socket.inet_aton(args.advertise_ip)
                            + struct.pack('!H', args.peer_port)})
        elif route.startswith('/api'):
            body = json.dumps({'Results': results, 'jacred': True}).encode()
        else:
            path = (root / route.lstrip('/')).resolve()
            if path.parent != root or path.suffix != '.torrent' or not path.is_file():
                self.send_error(404)
                return
            body = path.read_bytes()
        self.send_response(200)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *_args):
        pass


print(f'Synthetic fixtures: {len(results)}; libtorrent {lt.__version__}', flush=True)
ThreadingHTTPServer(('0.0.0.0', args.http_port), Handler).serve_forever()
