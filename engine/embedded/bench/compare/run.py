#!/usr/bin/env python3
"""Same seeds, same player model and same measurements for three torrent engines on a Linux host.

Everything (seeds, tracker, engine, client) runs in one user network namespace with no uplink,
so no engine can reach a public tracker or DHT. See README.md.
"""
import argparse
import http.server
import json
import mmap
import os
from pathlib import Path
import queue
import select
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

BENCH_DIR = Path(__file__).resolve().parent
# Not loopback: libtorrent's SSRF mitigation refuses a loopback tracker unless its path is /announce.
FIRST_SEED, SECOND_SEED = "10.77.0.2", "10.77.0.1"
MEDIA_SECONDS = 220
BUFFER_CAP = 64 << 20          # PLAYER_BUFFER_BYTES
START_SECONDS, REBUFFER_SECONDS = 1.0, 2.0  # Media3 DefaultLoadControl thresholds
MIB = 1 << 20


def now():
    return time.monotonic()


def ms(since):
    return round((now() - since) * 1000)


class Player:
    """One progressive HTTP load into a byte-capped buffer, drained at the media bitrate.

    Loading pauses (the socket is not read, so TCP pushes back) while the buffer holds
    BUFFER_CAP bytes. Playback starts with 1 s buffered, stops when the buffer is empty and
    resumes with 2 s buffered. Every received byte is compared with the source file.
    """

    def __init__(self, url, media, offset=0, seeking=True):
        self.url, self.media = url, media
        self.rate = len(media) / MEDIA_SECONDS
        self.sock = None
        self.corrupt = self.errors = self.received = 0
        self.open(offset)

    def open(self, offset):
        self.close()
        self.position = self.loaded = offset  # played up to / received up to
        self.state = "starting"
        self.stalls, self.stall_ms, self.stall_began = 0, 0, None
        self.asked = now()
        self.first_byte = self.ready = self.filled = None
        self.last = now()
        self.connect()

    def connect(self):
        parts = urllib.parse.urlsplit(self.url)
        self.sock = socket.create_connection((parts.hostname, parts.port), timeout=10)
        target = parts.path + ("?" + parts.query if parts.query else "")
        self.sock.sendall(
            f"GET {target} HTTP/1.1\r\nHost: {parts.netloc}\r\nRange: bytes={self.loaded}-\r\n"
            "Connection: close\r\n\r\n".encode())
        self.header = b""

    def close(self):
        if self.sock:
            self.sock.close()
            self.sock = None

    def take(self, data):
        if self.first_byte is None:
            self.first_byte = ms(self.asked)
        end = self.loaded + len(data)
        if self.media[self.loaded:end] != data:
            self.corrupt += len(data)
        self.loaded = end
        self.received += len(data)

    def read(self):
        data = self.sock.recv(65536)
        if not data:
            self.close()
            return
        if self.header is not None:
            self.header += data
            head, separator, body = self.header.partition(b"\r\n\r\n")
            if not separator:
                return
            if b" 206 " not in head.split(b"\r\n")[0] or f"bytes {self.loaded}-".encode() not in head:
                raise RuntimeError(f"bad response {head[:200]!r}")
            self.header = None
            if body:
                self.take(body)
            return
        self.take(data)

    def step(self):
        """Advance the clock once; wait at most 2 ms for data."""
        want = self.loaded - self.position < BUFFER_CAP and self.loaded < len(self.media)
        if self.sock is None and want:
            self.errors += 1  # the server closed early: load again from where it stopped
            time.sleep(0.05)
            try:
                self.connect()
            except OSError:
                return
        if want and self.sock and select.select([self.sock], [], [], 0.002)[0]:
            try:
                self.read()
            except (ConnectionError, TimeoutError):
                self.close()
        elif not want:
            time.sleep(0.002)
        at = now()
        elapsed, self.last = at - self.last, at
        buffered = self.loaded - self.position
        if self.state == "playing":
            self.position += min(buffered, self.rate * elapsed)
            self.position = int(self.position)
            if self.loaded <= self.position and self.loaded < len(self.media):
                self.state = "stalled"
                self.stalls += 1
                self.stall_began = at
        elif self.state == "starting" and buffered >= self.rate * START_SECONDS:
            self.state = "playing"
            self.ready = ms(self.asked)
        elif self.state == "stalled" and buffered >= self.rate * REBUFFER_SECONDS:
            self.state = "playing"
            self.stall_ms += round((at - self.stall_began) * 1000)
            self.stall_began = None
        if self.filled is None and buffered >= BUFFER_CAP:
            self.filled = ms(self.asked)

    def total_stall_ms(self):
        return self.stall_ms + (ms(self.stall_began) if self.stall_began else 0)


def play(players, seconds, each=None):
    """Run players until each has been past READY for `seconds` (or 60 s of starting)."""
    started = now()
    ready_at = None
    while True:
        for player in players:
            player.step()
        if ready_at is None and all(p.ready is not None for p in players):
            ready_at = now()
        if each:
            each(now() - started)
        if ready_at is not None and now() - ready_at >= seconds:
            return
        if ready_at is None and now() - started > 60:
            return


def fetch_range(url, media, offset, length=MIB):
    asked = now()
    request = urllib.request.Request(url, headers={"Range": f"bytes={offset}-{offset + length - 1}"})
    with urllib.request.urlopen(request, timeout=60) as response:
        first = response.read(1)
        first_byte = ms(asked)
        body = first + response.read()
    return {"first_byte_ms": first_byte, "total_ms": ms(asked),
            "ok": response.status == 206 and body == media[offset:offset + length]}


class Sampler(threading.Thread):
    """PSS each 200 ms, CPU time and disk writes of one process."""

    def __init__(self, pid):
        super().__init__(daemon=True)
        self.pid, self.peak, self.last, self.stop = pid, 0, 0, threading.Event()
        self.cpu = self.write_bytes = self.wchar = 0
        self.start()

    def run(self):
        ticks = os.sysconf("SC_CLK_TCK")
        while not self.stop.wait(0.2):
            try:
                rollup = Path(f"/proc/{self.pid}/smaps_rollup").read_text()
                self.last = int(rollup.split("\nPss:")[1].split()[0])
                self.peak = max(self.peak, self.last)
                stat = Path(f"/proc/{self.pid}/stat").read_text().rpartition(")")[2].split()
                self.cpu = (int(stat[11]) + int(stat[12])) / ticks
                io = dict(line.split(": ") for line in Path(f"/proc/{self.pid}/io").read_text().splitlines())
                self.write_bytes, self.wchar = int(io["write_bytes"]), int(io["wchar"])
            except (OSError, IndexError, KeyError):
                return


class Engine:
    """An adapter process speaking the line protocol of nuvio-server / rqbit-server."""

    def __init__(self, command, log):
        self.log = open(log, "wb")
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.log)
        self.events = queue.Queue()
        threading.Thread(target=self.pump, daemon=True).start()
        self.sampler = Sampler(self.process.pid)
        self.wait("ready")
        self.streams = []

    def pump(self):
        for line in self.process.stdout:
            try:
                self.events.put(json.loads(line))
            except ValueError:
                self.log.write(line)

    def send(self, line):
        self.process.stdin.write((line + "\n").encode())
        self.process.stdin.flush()

    def wait(self, name, timeout=60):
        deadline = now() + timeout
        while True:
            event = self.events.get(timeout=max(0.01, deadline - now()))
            if event["event"] == name:
                return event
            if event["event"] == "error":
                raise RuntimeError(f"engine: {event}")

    def add(self, source):
        self.send(("magnet " if source.startswith("magnet:") else "torrent ") + source)

    def files(self):
        return sorted(self.wait("metadata")["files"], key=lambda f: f["path"])

    def stream(self, file):
        self.send(f"stream {file['index']}")
        event = self.wait("stream")
        self.streams.append(event["stream"])
        return event["url"]

    def stop_streams(self):
        for stream in self.streams:
            self.send(f"stop {stream}")
        self.streams = []

    def stats(self):
        self.send("stats")
        return self.wait("stats", 5)

    def close(self):
        asked = now()
        self.send("close")
        self.wait("closed", 30)
        closed = ms(asked)
        self.process.wait(30)
        result = {"close_ms": closed, "exit_ms": ms(asked)}
        self.sampler.stop.set()
        return result

    def kill(self):
        self.sampler.stop.set()
        if self.process.poll() is None:
            self.process.kill()
            self.process.wait()
        self.log.close()


class MonoServer(Engine):
    """cash94/rqbit as MonoServer uses it, driven through its TorrServer HTTP API."""

    PORT = 8099

    def __init__(self, binary, data, log, responsive, settings_override=None):
        data.mkdir(parents=True)
        settings = {"CacheSize": 256 * MIB, "ConnectionsLimit": 120, "RetrackersMode": 0, "EnableDHT": False,
                    "EnableUPNP": False, "EnableUTP": False, "EnableIPv6": False, "PeersListenPort": 5702,
                    "ResponsiveMode": responsive, "TorrStreamSettingsVersion": 4}
        settings.update(settings_override or {})
        (data / "settings.json").write_text(json.dumps(settings))
        self.log = open(log, "wb")
        self.process = subprocess.Popen([binary, str(self.PORT), str(data)], stdin=subprocess.DEVNULL,
                                        stdout=self.log, stderr=self.log)
        self.sampler = Sampler(self.process.pid)
        self.hash = None
        for _ in range(500):
            try:
                urllib.request.urlopen(f"http://127.0.0.1:{self.PORT}/echo", timeout=1).read()
                return
            except OSError:
                time.sleep(0.02)
        raise TimeoutError("MonoServer did not start")

    def api(self, body):
        request = urllib.request.Request(f"http://127.0.0.1:{self.PORT}/torrents", json.dumps(body).encode())
        with urllib.request.urlopen(request, timeout=60) as response:
            text = response.read()
        return json.loads(text) if text else None

    def add(self, source):
        # `/echo` answers before the torrent session is up; until then `add` gets HTTP 500.
        for attempt in range(100):
            try:
                self.hash = self.api({"action": "add", "link": source, "save_to_db": False})["hash"]
                return
            except urllib.error.HTTPError as error:
                if error.code != 500 or attempt == 99:
                    raise
                time.sleep(0.05)

    def files(self):
        deadline = now() + 60
        while now() < deadline:
            status = self.api({"action": "get", "hash": self.hash})
            if status.get("file_stats"):
                return [{"index": f["id"], "size": f["length"], "path": f["path"]} for f in status["file_stats"]]
            time.sleep(0.005)
        raise TimeoutError("no metadata")

    def stream(self, file):
        name = urllib.parse.quote(Path(file["path"]).name)
        return f"http://127.0.0.1:{self.PORT}/stream/{name}?link={self.hash}&index={file['index']}&play"

    def stop_streams(self):
        pass  # a reader ends with its HTTP connection

    def stats(self):
        status = self.api({"action": "get", "hash": self.hash})
        return {"peers": status.get("active_peers", 0), "seeds": status.get("connected_seeders", 0),
                "downloaded": status.get("bytes_read_data", 0)}

    def close(self):
        asked = now()
        if self.hash:
            self.api({"action": "drop", "hash": self.hash})
        closed = ms(asked)
        time.sleep(0.5)
        after_drop = self.sampler.last
        stopping = now()
        self.process.send_signal(signal.SIGTERM)
        self.process.wait(30)
        result = {"close_ms": closed, "exit_ms": closed + ms(stopping), "pss_after_drop_kib": after_drop}
        self.sampler.stop.set()
        return result


class Stand:
    def __init__(self, args, netem, output):
        self.args, self.netem, self.output = args, netem, output
        self.bench = args.bench
        self.fixture = self.bench / "fixture"
        self.seed_payload = {}

    def __enter__(self):
        self.fixture.mkdir(exist_ok=True)
        media = self.fixture / "buffering.mp4"
        if not media.exists():
            media.hardlink_to(self.args.media)  # read only: the generator skips an existing file
        subprocess.run(["ip", "link", "set", "lo", "up"], check=True)
        for address in (FIRST_SEED, SECOND_SEED):
            subprocess.run(["ip", "addr", "add", f"{address}/32", "dev", "lo"], check=True)
        self.seeds = subprocess.Popen(
            [sys.executable, "-u", str(BENCH_DIR.parent / "seed.py"), str(self.fixture), "--lan-ip", SECOND_SEED,
             "--episode-pair", "--first-bind", FIRST_SEED, "--netem", *self.netem,
             "--second-seed-limit", str(self.args.slow_seed),
             *(["--public-torrent"] if self.args.public else [])], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        ready = threading.Event()

        def pump():
            with open(self.output / f"seeds-{self.netem[0]}.log", "wb") as log:
                for line in self.seeds.stdout:
                    if line.startswith(b"seed,"):
                        _, _, number, payload = line.decode().split(",")
                        self.seed_payload[int(number)] = int(payload)
                        ready.set()
                    else:
                        log.write(line)

        threading.Thread(target=pump, daemon=True).start()
        if not ready.wait(600):
            raise TimeoutError("seeds did not start")

        fixture = self.fixture

        class Files(http.server.SimpleHTTPRequestHandler):
            def __init__(self, *a, **kw):
                super().__init__(*a, directory=str(fixture), **kw)

            def log_message(self, *_):
                pass

        self.files = http.server.ThreadingHTTPServer(("127.0.0.1", 5691), Files)
        threading.Thread(target=self.files.serve_forever, daemon=True).start()
        handle = open(media, "rb")
        self.media = mmap.mmap(handle.fileno(), 0, access=mmap.ACCESS_READ)
        return self

    def __exit__(self, *_):
        self.files.shutdown()
        self.seeds.send_signal(signal.SIGINT)
        try:
            self.seeds.wait(15)
        except subprocess.TimeoutExpired:
            self.seeds.kill()

    def engine(self, variant, run):
        data = self.output / "data" / run
        shutil.rmtree(data, ignore_errors=True)
        data.parent.mkdir(parents=True, exist_ok=True)
        log = self.output / f"{run}.log"
        if variant == "N":
            data.mkdir()
            return Engine([self.bench / "target-n/release/bench-nuvio", str(data), "256"], log), data
        if variant.startswith("U"):
            data.mkdir()
            command = [self.bench / "target-u/release/bench-rqbit", str(data), "disk" if "disk" in variant else "ram"]
            if "default" in variant:
                command = command[:2] + ["disk", "default"]
            elif "-w" in variant:  # U-w32: the request window per peer
                command.append(variant.split("-w")[1])
            return Engine(command, log), data
        # `monoserver-unpaced`: the same commit with `paced_requests: false` in engine.rs, its only constant under test.
        source = "monoserver-unpaced" if variant == "R-unpaced" else "monoserver-rust"
        binary = self.bench / source / "rust/target/release/MonoServer"
        # MonoServer's own defaults are a 64 MiB cache and 25 connections.
        override = {"CacheSize": 64 * MIB, "ConnectionsLimit": 25} if variant == "R-default" else None
        return MonoServer(binary, data, log, variant != "R-checked", override), data

    def source(self, variant):
        if variant.startswith("R"):
            return "http://127.0.0.1:5691/host.torrent"
        return str(self.fixture / "host.torrent")

    def magnet(self):
        import libtorrent
        info = libtorrent.torrent_info(str(self.fixture / "host.torrent"))
        tracker = urllib.parse.quote(f"http://{FIRST_SEED}:5690/host", safe="")
        return f"magnet:?xt=urn:btih:{info.info_hash()}&dn=bench&tr={tracker}"


def cpu_busy():
    """Share of all cores busy during two seconds, measured while no engine of ours runs."""
    start = cpu_ticks()
    time.sleep(2)
    return busy_since(start)


def wait_quiet(limit):
    for attempt in range(90):
        busy = cpu_busy()
        if busy <= limit:
            break
        print(f"busy {busy}, waiting", flush=True)
        time.sleep(20)
    return {"busy_before": busy, "loadavg": os.getloadavg()[0]}


def cpu_ticks():
    values = [int(v) for v in Path("/proc/stat").read_text().split("\n")[0].split()[1:9]]
    return sum(values), values[3] + values[4]


def busy_since(start):
    total, idle = cpu_ticks()
    return round(1 - (idle - start[1]) / max(1, total - start[0]), 3)


def disk_usage(path):
    return sum(f.stat().st_blocks * 512 for f in path.rglob("*") if f.is_file())


def measure(stand, variant, run):
    result = {"run": run, "variant": variant, "netem": " ".join(stand.netem), **wait_quiet(stand.args.max_busy)}
    engine, data = stand.engine(variant, run)
    media = stand.media
    try:
        seeds_before = sum(stand.seed_payload.values())
        second_before = stand.seed_payload.get(2, 0)
        ticks = cpu_ticks()
        added = now()
        engine.add(stand.source(variant))
        files = engine.files()
        result["metadata_ms"] = ms(added)
        url = engine.stream(files[0])
        player = Player(url, media)
        asked_after_add = ms(added)
        pss = {}

        def sample(elapsed):
            if elapsed > 20 and "steady" not in pss:
                pss["steady"] = engine.sampler.last
                pss["peers"] = engine.stats()["peers"]

        play([player], 30, sample)
        if player.ready is None:
            raise RuntimeError(f"no playback within 60 s, peers {engine.stats()['peers']}")
        result["start"] = {"first_byte_ms": player.first_byte, "ready_ms": player.ready,
                           "add_to_first_byte_ms": asked_after_add + (player.first_byte or 0),
                           "add_to_ready_ms": asked_after_add + (player.ready or 0)}
        fill = player.filled
        result["fill_ms"] = fill
        result["fill_mbps"] = round((BUFFER_CAP * 8 / 1e6) / ((fill - player.first_byte) / 1000), 1) if fill else None
        result["play"] = {"stalls": player.stalls, "stall_ms": player.total_stall_ms(),
                          "http_mbps": round(player.received * 8 / 1e6 / (now() - player.asked), 1)}
        for label, position, seconds in (("seek_forward", 170, 12), ("seek_back", 20, 8)):
            player.open(int(len(media) * position / MEDIA_SECONDS))
            play([player], seconds)
            result[label] = {"first_byte_ms": player.first_byte, "ready_ms": player.ready,
                             "stalls": player.stalls, "stall_ms": player.total_stall_ms()}
        player.close()
        result["errors"], result["corrupt_bytes"] = player.errors, player.corrupt
        engine.stop_streams()
        url = engine.stream(files[0])
        result["far_range"] = fetch_range(url, media, 1536 * MIB)
        result["far_repeat"] = fetch_range(url, media, 1536 * MIB)
        result["head_range"] = fetch_range(url, media, 0)
        engine.stop_streams()
        switched = now()
        url = engine.stream(files[1])
        second = Player(url, media)
        asked_after_switch = ms(switched)
        play([second], 6)
        second.close()
        result["switch"] = {"first_byte_ms": asked_after_switch + (second.first_byte or 0),
                            "ready_ms": asked_after_switch + (second.ready or 0),
                            "stalls": second.stalls, "stall_ms": second.total_stall_ms()}
        result["errors"] += second.errors
        result["corrupt_bytes"] += second.corrupt
        delivered = player.received + second.received + 3 * MIB
        time.sleep(1.1)  # the seeds report once a second
        result["seed_payload_mib"] = round((sum(stand.seed_payload.values()) - seeds_before) / MIB)
        result["delivered_mib"] = round(delivered / MIB)
        result["second_seed_mib"] = round((stand.seed_payload.get(2, 0) - second_before) / MIB)
        result["pss_steady_mib"] = round(pss.get("steady", 0) / 1024)
        result["peers"] = pss.get("peers")
        result["pss_peak_mib"] = round(engine.sampler.peak / 1024)
        result["pss_end_mib"] = round(engine.sampler.last / 1024)
        result["cpu_s"] = round(engine.sampler.cpu, 1)
        result["disk_used_mib"] = round(disk_usage(data) / MIB, 2)
        result["busy_during"] = busy_since(ticks)
        stats = engine.stats()
        result["engine_downloaded_mib"] = round((stats.get("downloaded") or 0) / MIB)
        if "finished_events" in stats:
            result["finished_events"] = stats["finished_events"]
        result["close"] = engine.close()
        result["written_mib"] = round(engine.sampler.write_bytes / MIB, 2)
    except Exception as error:
        result["failed"] = f"{type(error).__name__}: {error}"
    finally:
        engine.kill()
        shutil.rmtree(data, ignore_errors=True)
    return result


def block_seed(port, blocked):
    if blocked:
        subprocess.run(["nft", "-f", "-"], check=True, input=f"""
table inet cut {{
  chain input {{ type filter hook input priority 0;
    tcp dport {port} reject with tcp reset
    tcp sport {port} reject with tcp reset
  }}
}}
""".encode())
    else:
        subprocess.run(["nft", "delete", "table", "inet", "cut"], check=True)


def functional(stand, variant, run, check):
    result = {"run": run, "variant": variant, "netem": " ".join(stand.netem), "check": check, **wait_quiet(1)}
    engine, data = stand.engine(variant, run)
    media = stand.media
    try:
        if check == "magnet":
            added = now()
            engine.add(stand.magnet())
            files = engine.files()
            result["metadata_ms"] = ms(added)
            result["files"] = len(files)
            result["head"] = fetch_range(engine.stream(files[0]), media, 0)
            result["close"] = engine.close()
        elif check == "close-before-metadata":
            unknown = "f" * 40
            tracker = urllib.parse.quote("http://127.0.0.1:1/announce", safe="")
            magnet = f"magnet:?xt=urn:btih:{unknown}&tr={tracker}"
            if isinstance(engine, MonoServer):
                threading.Thread(target=lambda: engine.add(magnet), daemon=True).start()
                time.sleep(3)
                engine.hash = unknown
            else:
                engine.add(magnet)
                time.sleep(3)
            result["pss_before_close_mib"] = round(engine.sampler.last / 1024)
            result["close"] = engine.close()
            result["exit_code"] = engine.process.returncode
        elif check == "seed-loss":
            engine.add(stand.source(variant))
            player = Player(engine.stream(engine.files()[0]), media)
            timeline, state = [], {"cut": False, "restored": False, "next": 0, "back": None}

            def step(elapsed):
                if elapsed >= 10 and not state["cut"]:
                    block_seed(5688, True)
                    state["cut"] = True
                if elapsed >= 30 and not state["restored"]:
                    block_seed(5688, False)
                    state["restored"] = now()
                if elapsed >= state["next"]:
                    state["next"] = elapsed + 0.5
                    peers = engine.stats()["peers"]
                    timeline.append((round(elapsed, 1), peers, player.stalls))
                    if state["restored"] and state["back"] is None and peers and peers >= 2:
                        state["back"] = round(now() - state["restored"], 1)

            play([player], 90, step)
            player.close()
            result.update(stalls=player.stalls, stall_ms=player.total_stall_ms(), errors=player.errors,
                          corrupt_bytes=player.corrupt, seed_back_s=state["back"],
                          peers_during_cut=sorted({p for t, p, _ in timeline if 12 < t < 29 and p is not None}),
                          timeline=timeline)
            result["close"] = engine.close()
        elif check == "two-streams":
            engine.add(stand.source(variant))
            first = engine.files()[0]
            one = Player(engine.stream(first), media)
            two = Player(engine.stream(first), media, int(len(media) * 0.6))
            play([one, two], 30)
            for label, player in (("first", one), ("second", two)):
                result[label] = {"first_byte_ms": player.first_byte, "ready_ms": player.ready,
                                 "stalls": player.stalls, "stall_ms": player.total_stall_ms(),
                                 "errors": player.errors, "corrupt_bytes": player.corrupt,
                                 "mbps": round(player.received * 8 / 1e6 / (now() - player.asked), 1)}
                player.close()
            result["pss_peak_mib"] = round(engine.sampler.peak / 1024)
            result["close"] = engine.close()
    except Exception as error:
        result["failed"] = f"{type(error).__name__}: {error}"
    finally:
        engine.kill()
        if check == "seed-loss":
            subprocess.run(["nft", "delete", "table", "inet", "cut"], capture_output=True)
        shutil.rmtree(data, ignore_errors=True)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="results directory, outside git")
    parser.add_argument("--bench", type=Path, required=True, help="directory with the built engines")
    parser.add_argument("--media", type=Path, required=True, help="buffering.mp4 of the existing fixture")
    parser.add_argument("--netem", nargs=2, default=["60ms", "1%"], metavar=("DELAY", "LOSS"))
    parser.add_argument("--slow-seed", type=int, default=0, metavar="KIB_PER_SECOND", help="limit the second seed")
    parser.add_argument("--public", action="store_true",
                        help="no private flag; needed by the magnet check: libtorrent seeds give no private metadata")
    parser.add_argument("--variants", default="N,R,R-checked,U")
    parser.add_argument("--rounds", type=int, default=5)
    parser.add_argument("--checks", help="functional checks instead of measurements")
    parser.add_argument("--max-busy", type=float, default=0.3, help="wait while other load is above this")
    parser.add_argument("--inside", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    if not args.inside:
        os.execvp("unshare", ["unshare", "-Urn", "--kill-child", sys.executable, "-u", __file__, *sys.argv[1:],
                              "--inside"])
    args.output.mkdir(parents=True, exist_ok=True)
    args.bench, args.media = args.bench.resolve(), args.media.resolve()
    variants = args.variants.split(",")
    label = args.netem[0]
    log = args.output / "results.jsonl"
    # An interrupted series is continued by the same command: finished quiet runs are not repeated.
    done = {r["run"] for r in map(json.loads, log.read_text().splitlines()) if r.get("loaded") is False} \
        if log.exists() else set()
    with Stand(args, args.netem, args.output) as stand, open(log, "a") as results:
        def record(result):
            results.write(json.dumps(result) + "\n")
            results.flush()
            print(json.dumps({k: v for k, v in result.items() if k != "timeline"}), flush=True)

        if args.checks:
            for check in args.checks.split(","):
                for variant in variants:
                    record(functional(stand, variant, f"{label}-{check}-{variant}", check))
            return
        for round_number in range(args.rounds):
            shift = round_number % len(variants)
            order = variants[shift:] + variants[:shift]
            if round_number % 2:
                order = order[::-1]
            for variant in order:
                if f"{label}-{round_number + 1}-{variant}" in done:
                    continue
                for attempt in range(1, 5):
                    result = measure(stand, variant, f"{label}-{round_number + 1}-{variant}")
                    # Another build on the host during the run makes it incomparable: take it again.
                    result["attempt"] = attempt
                    result["loaded"] = result.get("busy_during", 1) > args.max_busy + 0.1
                    record(result)
                    if not result["loaded"]:
                        break


if __name__ == "__main__":
    main()
