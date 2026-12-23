#!/usr/bin/env python3
"""Original CBR media and two private local BitTorrent seeds."""
import argparse
import asyncio
import http.server
import ipaddress
from pathlib import Path
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
from urllib.parse import unquote_to_bytes, urlsplit

import libtorrent as lt


def fixture(root):
    movie = root / "buffering.mp4"
    if movie.exists():
        return movie
    segment = root / "segment.mp4"
    subprocess.run([
        "ffmpeg", "-nostdin", "-y", "-v", "error",
        "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=30",
        "-t", "10", "-an", "-c:v", "libx264", "-preset", "ultrafast",
        "-pix_fmt", "yuv420p", "-level:v", "5.1", "-g", "30", "-b:v", "90M",
        "-minrate", "90M", "-maxrate", "90M", "-bufsize", "90M",
        "-x264-params", "nal-hrd=cbr", str(segment),
    ], check=True)
    playlist = root / "segments.txt"
    playlist.write_text("file segment.mp4\n" * 22)
    pending = root / "buffering.tmp.mp4"
    subprocess.run([
        "ffmpeg", "-nostdin", "-y", "-v", "error", "-f", "concat", "-i", str(playlist),
        "-c", "copy", "-movflags", "+faststart", str(pending),
    ], check=True)
    if pending.stat().st_size * 8 < 80_000_000 * 220:
        raise RuntimeError("Fixture fell below 80 Mbit/s")
    pending.rename(movie)
    return movie


def start_seeds(root, info, addresses):
    seeds = []
    for host, port in zip(addresses, (5688, 5689), strict=True):
        seed = lt.session({
            "listen_interfaces": f"{host}:{port}", "enable_dht": False,
            "enable_lsd": False, "enable_upnp": False, "enable_natpmp": False,
            "enable_incoming_utp": False, "enable_outgoing_utp": False,
        })
        handle = seed.add_torrent({
            "ti": info, "save_path": str(root), "flags": lt.torrent_flags.seed_mode,
        })
        seeds.append((seed, handle))
    return seeds


async def relay(reader, writer, connect):
    try:
        upstream_reader, upstream_writer = await connect()
        try:
            async def copy(source, destination):
                while chunk := await source.read(65536):
                    destination.write(chunk)
                    await destination.drain()
                destination.write_eof()

            await asyncio.gather(copy(reader, upstream_writer), copy(upstream_reader, writer))
        finally:
            upstream_writer.close()
    except OSError:
        pass
    finally:
        writer.close()


async def namespace_worker(root, sockets, delay, loss, slow="0"):
    subprocess.run(["ip", "link", "set", "lo", "up"], check=True)
    subprocess.run(["tc", "qdisc", "add", "dev", "lo", "root", "netem",
                    "delay", delay, "loss", loss], check=True)
    info = lt.torrent_info((root / "seed.torrent").read_bytes())
    seeds = start_seeds(root, info, ("127.0.0.1", "127.0.0.2"))
    if int(slow):
        seeds[1][1].set_upload_limit(int(slow) * 1024)
    servers = []
    for port, host in zip((5688, 5689), ("127.0.0.1", "127.0.0.2"), strict=True):
        servers.append(await asyncio.start_unix_server(
            lambda r, w, addr=host, p=port: relay(r, w, lambda: asyncio.open_connection(addr, p)),
            path=Path(sockets) / str(port),
        ))
    print(f"netem {delay} {loss} on {len(seeds)} seeds", flush=True)
    await asyncio.gather(sample_seed_payload(seeds), *(server.serve_forever() for server in servers))


async def sample_seed_payload(seeds):
    while True:
        for index, (_, handle) in enumerate(seeds, start=1):
            print(f"seed,{time.time_ns() // 1_000_000},{index},{handle.status().total_payload_upload}",
                  flush=True)
        await asyncio.sleep(1)


async def exposed_peers(sockets, addresses):
    servers = []
    for port, host in zip((5688, 5689), addresses, strict=True):
        servers.append(await asyncio.start_server(
            lambda r, w, p=port: relay(r, w, lambda: asyncio.open_unix_connection(Path(sockets) / str(p))),
            str(host), port,
        ))
    await asyncio.gather(*(server.serve_forever() for server in servers))


def stop(_signal, _frame):
    raise KeyboardInterrupt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--lan-ip", type=ipaddress.IPv4Address, required=True)
    parser.add_argument("--device-first-peer", type=ipaddress.IPv4Address,
                        default=ipaddress.IPv4Address("10.0.2.2"))
    parser.add_argument("--first-bind", type=ipaddress.IPv4Address,
                        default=ipaddress.IPv4Address("127.0.0.1"))
    parser.add_argument("--netem", nargs=2, metavar=("DELAY", "LOSS"),
                        help="shape only seed TCP in a user network namespace, e.g. 30ms 1%%")
    parser.add_argument("--episode-pair", action="store_true",
                        help="create a two-file torrent for the longer playback and switch probe")
    parser.add_argument("--second-seed-limit", type=int, default=0, metavar="KIB_PER_SECOND",
                        help="make the second seed a slow peer (with --netem only)")
    parser.add_argument("--public-torrent", action="store_true",
                        help="no private flag: seeds then answer magnet metadata requests (isolated network only)")
    args = parser.parse_args()
    signal.signal(signal.SIGTERM, stop)
    root = args.directory.resolve()
    root.mkdir(parents=True, exist_ok=True)
    movie = fixture(root)
    files = lt.file_storage()
    if args.episode_pair:
        episodes = root / "episodes"
        episodes.mkdir(exist_ok=True)
        for number in (1, 2):
            episode = episodes / f"Episode-{number:02}.mp4"
            if not episode.exists():
                episode.hardlink_to(movie)
            if not episode.samefile(movie):
                raise RuntimeError("Episode file does not point to the shared fixture")
        lt.add_files(files, str(episodes))
    else:
        lt.add_files(files, str(movie))
    creator = lt.create_torrent(files, 1024 * 1024, flags=lt.create_torrent.v1_only)
    creator.set_priv(not args.public_torrent)
    lt.set_piece_hashes(creator, str(root))
    data = creator.generate()
    encoded = lt.bencode(data)
    info = lt.torrent_info(encoded)
    (root / "seed.torrent").write_bytes(encoded)
    for label, host in (("device", args.device_first_peer), ("host", args.first_bind)):
        data[b"announce"] = f"http://{host}:5690/{label}".encode()
        (root / f"{label}.torrent").write_bytes(lt.bencode(data))

    class Tracker(http.server.BaseHTTPRequestHandler):
        def log_message(self, _format, *_args):
            pass

        def do_GET(self):
            target = urlsplit(self.path)
            if target.path == "/trackers.txt":
                body = f"http://{args.first_bind}:5690/host\n".encode()
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            first = {"/device": args.device_first_peer, "/host": args.first_bind}.get(target.path)
            expected = bytes.fromhex(str(info.info_hash()))
            # parse_qs decodes arbitrary infohash bytes as UTF-8, so decode that field separately.
            hashes = [unquote_to_bytes(field[10:].replace("+", " ")) for field in target.query.split("&")
                      if field.startswith("info_hash=")]
            if first is None or hashes != [expected]:
                self.send_error(404)
                return
            peers = b"".join(socket.inet_aton(str(host)) + struct.pack("!H", port)
                             for host, port in ((first, 5688), (args.lan_ip, 5689)))
            body = lt.bencode({"interval": 5, "complete": 2, "peers": peers})
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    addresses = (args.first_bind, args.lan_ip)
    with http.server.ThreadingHTTPServer(("0.0.0.0", 5690), Tracker) as tracker:
        print(f"Ready: {movie.stat().st_size} bytes, {info.num_pieces()} pieces, {info.info_hash()}", flush=True)
        if args.netem is None:
            seeds = start_seeds(root, info, addresses)
            try:
                tracker.serve_forever()
            finally:
                seeds.clear()
            return
        with tempfile.TemporaryDirectory(prefix="plasma-seeds-") as sockets:
            worker = subprocess.Popen([
                "unshare", "-Urn", "--kill-child", sys.executable, __file__,
                "_namespace_worker", str(root), sockets, *args.netem, str(args.second_seed_limit),
            ])
            try:
                for _ in range(100):
                    if (Path(sockets) / "5689").is_socket():
                        break
                    if worker.poll() is not None:
                        raise RuntimeError(f"Seed namespace exited with {worker.returncode}")
                    time.sleep(0.1)
                else:
                    raise TimeoutError("Seed namespace did not start")
                threading.Thread(target=tracker.serve_forever, daemon=True).start()
                try:
                    asyncio.run(exposed_peers(sockets, addresses))
                finally:
                    tracker.shutdown()
            finally:
                # unshare waits on its child and can ignore SIGTERM while waiting.
                # --kill-child closes the seed process when the namespace owner exits.
                worker.kill()
                worker.wait()


if __name__ == "__main__":
    try:
        if len(sys.argv) == 7 and sys.argv[1] == "_namespace_worker":
            asyncio.run(namespace_worker(Path(sys.argv[2]), *sys.argv[3:]))
        else:
            main()
    except KeyboardInterrupt:
        pass
