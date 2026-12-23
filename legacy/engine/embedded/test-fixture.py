#!/usr/bin/env python3
"""Generate an original synthetic movie and seed it locally; requires ffmpeg and python-libtorrent.
Run: python3 engine/embedded/test-fixture.py /tmp/a16-fixture
Only the emulator at 10.0.2.2 uses the tracker; no public trackers or copyrighted media.
"""
import http.server
import libtorrent as lt
from pathlib import Path
import socket
import struct
import subprocess
import sys

root = Path(sys.argv[1]).resolve()
root.mkdir(parents=True, exist_ok=True)
movie = root / "fixture"
movie.mkdir(exist_ok=True)
subprocess.run(["ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "45",
                "-c:v", "libx264", "-preset", "ultrafast", "-g", "24", "-c:a", "aac", "-movflags", "+faststart",
                str(movie / "test.mp4")], check=True)
(movie / "test.srt").write_text("1\n00:00:00,000 --> 00:00:40,000\nPlasma TV local fixture\n")
files = lt.file_storage()
lt.add_files(files, str(movie))
creator = lt.create_torrent(files, 64 * 1024, flags=lt.create_torrent.v1_only)
creator.add_tracker("http://10.0.2.2:5690/announce")
lt.set_piece_hashes(creator, str(root))
data = creator.generate()
encoded = lt.bencode(data)
(root / "a16.torrent").write_bytes(encoded)
info = lt.torrent_info(encoded)
seed = lt.session({"listen_interfaces": "0.0.0.0:5688", "enable_dht": False,
                   "enable_lsd": False, "enable_upnp": False, "enable_natpmp": False})
handle = seed.add_torrent({"ti": info, "save_path": str(root), "flags": lt.torrent_flags.seed_mode})
magnet = lt.make_magnet_uri(info) + "&x.pe=10.0.2.2:5688"
(root / "magnet").write_text(magnet)

# A second release of the same synthetic file, with a distinct infohash and the same local seed.
data[b"info"][b"source"] = b"alternate local release"
alternate = lt.torrent_info(lt.bencode(data))
seed.add_torrent({"ti": alternate, "save_path": str(root), "flags": lt.torrent_flags.seed_mode})
(root / "alternate-magnet").write_text(lt.make_magnet_uri(alternate) + "&x.pe=10.0.2.2:5688")

class Tracker(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        body = lt.bencode({"interval": 2, "peers": socket.inet_aton("10.0.2.2") + struct.pack("!H", 5688)})
        self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *_):
        pass

print(magnet, flush=True)
http.server.HTTPServer(("0.0.0.0", 5690), Tracker).serve_forever()
